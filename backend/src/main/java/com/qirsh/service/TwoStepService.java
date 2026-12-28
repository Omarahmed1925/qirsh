package com.qirsh.service;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;
import java.util.stream.Stream;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.qirsh.exception.ApiException;
import com.qirsh.model.LoginAttempts;
import com.qirsh.model.RecoveryCode;
import com.qirsh.model.TwoStep;
import com.qirsh.model.User;
import com.qirsh.repository.LoginAttemptsRepository;
import com.qirsh.repository.RecoveryCodeRepository;
import com.qirsh.repository.TwoStepRepository;
import com.qirsh.repository.UserRepository;
import com.qirsh.util.SecretBox;
import com.qirsh.util.Totp;
import com.qirsh.util.WaitTime;
import com.qirsh.util.Words;

/** A code from an authenticator app, asked for after the password. */
@Service
public class TwoStepService {

    /** Where a code is asked for. Each has its own count, so whoever guesses at one can't close the other to the owner. */
    public enum Asked { LOGIN, NEW_PASSWORD, SETTINGS }

    /** What someone puts in their app: by scanning {@code link} as a QR code, or by typing {@code secret}. */
    public record Setup(String secret, String link) {
    }

    /** Works for 5 tries in 15 minutes, as a password from one place. */
    private static final int MOST_TRIES = LoginAttempts.FROM_ONE_PLACE;
    /**
     * Whoever steals a password could turn this on and keep the owner out. So for this long, a new password by email needs
     * no code and turns it off again.
     */
    static final Duration CAN_BE_UNDONE_FOR = Duration.ofDays(3);
    private static final int SECRET_BYTES = 20;
    private static final int RECOVERY_CODES = 10;
    private static final int RECOVERY_CODE_LENGTH = 10;
    /** Without letters and digits that look alike. */
    private static final String LETTERS = "abcdefghjkmnpqrstuvwxyz23456789";

    private final SecureRandom random = new SecureRandom();
    private final TwoStepRepository twoSteps;
    private final RecoveryCodeRepository recoveryCodes;
    private final LoginAttemptsRepository attempts;
    private final UserRepository users;
    private final SecretBox box;
    private final Notices notices;
    private final TransactionTemplate transaction;

    TwoStepService(TwoStepRepository twoSteps, RecoveryCodeRepository recoveryCodes, LoginAttemptsRepository attempts,
            UserRepository users, SecretBox box, Notices notices, TransactionTemplate transaction) {
        this.twoSteps = twoSteps;
        this.recoveryCodes = recoveryCodes;
        this.attempts = attempts;
        this.users = users;
        this.box = box;
        this.notices = notices;
        this.transaction = transaction;
    }

    @Transactional(readOnly = true)
    public boolean isOn(long userId) {
        return twoSteps.isOn(userId);
    }

    /** Whether a new password by email takes a code. */
    @Transactional(readOnly = true)
    public boolean guardsNewPassword(long userId) {
        return twoSteps.findById(userId).filter(t -> t.isOn() && !canBeUndone(t)).isPresent();
    }

    private static boolean canBeUndone(TwoStep twoStep) {
        return twoStep.getConfirmedAt().plus(CAN_BE_UNDONE_FOR).isAfter(Instant.now());
    }

    /** For when the owner of the inbox chose a new password. */
    @Transactional
    public void undoIfNew(long userId) {
        twoSteps.findForUpdate(userId).filter(t -> t.isOn() && canBeUndone(t)).ifPresent(t -> stop(userId));
    }

    @Transactional(readOnly = true)
    public int recoveryCodesLeft(long userId) {
        return recoveryCodes.countByUserId(userId);
    }

    /** Nothing is asked for until {@link #confirm}. Starting again gives a new secret, and the one before never works. */
    @Transactional
    public Setup start(long userId) {
        requireUsable();
        // Locked, so two starts at once can't both add the row.
        User user = lockUser(userId);
        byte[] secret = new byte[SECRET_BYTES];
        random.nextBytes(secret);
        byte[] closed = box.close(secret, userId);
        TwoStep known = twoSteps.findForUpdate(userId).orElse(null);
        if (known == null) {
            twoSteps.save(new TwoStep(userId, closed));
        } else if (known.isOn()) {
            throw alreadyOn();
        } else {
            known.replaceSecret(closed);
        }
        String text = Totp.base32(secret);
        return new Setup(text, "otpauth://totp/Qirsh:" + URLEncoder.encode(user.getEmail(), StandardCharsets.UTF_8)
                + "?secret=" + text + "&issuer=Qirsh");
    }

    /** The first right code turns it on. Returns the recovery codes, which can't be seen again. */
    @Transactional
    public List<String> confirm(long userId, String code) {
        requireUsable();
        TwoStep twoStep = twoSteps.findForUpdate(userId).orElseThrow(() ->
                ApiException.conflict("NOT_STARTED", "Start again: this step is out of date."));
        if (twoStep.isOn()) {
            throw alreadyOn();
        }
        if (!useAppCode(twoStep, userId, clean(code))) {
            throw wrongCode();
        }
        twoStep.confirm();
        notices.add(emailOf(userId), Words.of("Two-step login is on", "تم تفعيل تسجيل الدخول بخطوتين"), Words.of("""
                From now on, logging in to Qirsh takes your password and a code from your authenticator app.

                Keep your recovery codes in a safe place. Without your phone, they are the only way in.

                If this wasn't you, someone knows your password. Choose "Forgot your password?" on Qirsh within %s days: that
                turns it off again.
                """, """
                من الآن، يحتاج تسجيل الدخول إلى قرش إلى كلمة المرور ورمز من تطبيق المصادقة.

                احفظ رموز الاسترداد في مكان آمن. بدون هاتفك، هي الطريقة الوحيدة للدخول.

                إذا لم يكن هذا أنت، فهناك من يعرف كلمة مرورك. اختر «نسيت كلمة المرور؟» في قرش خلال %s أيام، وسيتوقف ذلك.
                """).with(CAN_BE_UNDONE_FOR.toDays()));
        return newRecoveryCodes(userId);
    }

    /** The old ones stop working. The code must have been checked with {@link #requireCode}. */
    @Transactional
    public List<String> replaceRecoveryCodes(long userId) {
        twoSteps.findForUpdate(userId).filter(TwoStep::isOn).orElseThrow(TwoStepService::notOn);
        return newRecoveryCodes(userId);
    }

    /** The code must have been checked with {@link #requireCode}. */
    @Transactional
    public void stop(long userId) {
        twoSteps.findForUpdate(userId).filter(TwoStep::isOn).ifPresent(twoStep -> {
            recoveryCodes.deleteAllOf(userId);
            twoSteps.delete(twoStep);
            notices.add(emailOf(userId), Words.of("Two-step login is off", "تم إيقاف تسجيل الدخول بخطوتين"), Words.of("""
                    From now on, logging in to Qirsh takes only your password.

                    If this wasn't you, choose "Forgot your password?" on Qirsh, and turn two-step login on again.
                    """, """
                    من الآن، يحتاج تسجيل الدخول إلى قرش إلى كلمة المرور فقط.

                    إذا لم يكن هذا أنت، فاختر «نسيت كلمة المرور؟» في قرش، ثم فعّل تسجيل الدخول بخطوتين من جديد.
                    """));
        });
    }

    /**
     * Refuses, unless two-step login is off or this is a right code: one from the app that wasn't used yet, or a recovery
     * code, which it uses up. Not one transaction: the count has to stay when the code is refused.
     */
    public void requireCode(User user, String code, Asked where) {
        if (!isOn(user.getId())) {
            return;
        }
        String given = clean(code);
        if (given.isEmpty()) {
            throw ApiException.unprocessable("CODE_NEEDED", "Enter the code from your authenticator app.");
        }
        requireUsable();
        // The moment of the last new password is part of it, so choosing one ends the wait for the next login.
        String count = box.hash("tries\n" + where + "\n" + user.getId() + "\n" + user.getEmailVerifiedAt());
        // Counted as wrong before checking, so of many guesses at once only the allowed number is checked.
        int tries = transaction.execute(tx -> countAsWrong(count));
        boolean right = transaction.execute(tx -> {
            TwoStep twoStep = twoSteps.findForUpdate(user.getId()).orElse(null);
            boolean ok = twoStep == null || useAppCode(twoStep, user.getId(), given)
                    || recoveryCodes.use(hashOf(given, user.getId()), user.getId()) == 1;
            if (ok) {
                attempts.lock(count);
                attempts.deleteById(count);
            } else if (tries == MOST_TRIES) {
                notices.add(user.getEmail(), Words.of("Someone may know your password", "ربما يعرف شخص آخر كلمة مرورك"), Words.of("""
                        Someone entered %s wrong login codes for your Qirsh account. They could only do that %s.

                        If this wasn't you, choose "Forgot your password?" on Qirsh and take a new password.
                        """, """
                        أدخل شخص رموز دخول خاطئة لحسابك في قرش %s مرات. لا يمكن ذلك إلا %s.

                        إذا لم يكن هذا أنت، فاختر «نسيت كلمة المرور؟» في قرش واختر كلمة مرور جديدة.
                        """).with(MOST_TRIES, switch (where) {
                            case LOGIN -> Words.of("with your password", "بكلمة مرورك");
                            case NEW_PASSWORD -> Words.of("with a link from your email", "برابط من بريدك");
                            case SETTINGS -> Words.of("while logged in, with your password", "بعد تسجيل الدخول وبكلمة مرورك");
                        }));
            }
            return ok;
        });
        if (!right) {
            throw wrongCode();
        }
    }

    private int countAsWrong(String count) {
        attempts.lock(count);
        LoginAttempts tries = attempts.findById(count).orElseGet(() -> new LoginAttempts(count));
        Instant now = Instant.now();
        if (tries.mustWait(MOST_TRIES, now)) {
            long seconds = tries.secondsLeft(now);
            throw ApiException.tooManyRequests("TOO_MANY_CODES", "Too many wrong codes. Try again in "
                    + WaitTime.inWords(Duration.ofSeconds(seconds)) + ".", seconds);
        }
        tries.addWrongPassword(now);
        return attempts.save(tries).getWrongPasswords();
    }

    private boolean useAppCode(TwoStep twoStep, long userId, String code) {
        OptionalLong step = Totp.stepOf(code, box.open(twoStep.getSecret(), userId), Instant.now(), twoStep.getLastStep());
        step.ifPresent(twoStep::used);
        return step.isPresent();
    }

    private List<String> newRecoveryCodes(long userId) {
        recoveryCodes.deleteAllOf(userId);
        List<String> codes = Stream.generate(this::newRecoveryCode).distinct().limit(RECOVERY_CODES).toList();
        recoveryCodes.saveAll(codes.stream().map(c -> new RecoveryCode(hashOf(clean(c), userId), userId)).toList());
        return codes;
    }

    private String newRecoveryCode() {
        StringBuilder code = new StringBuilder();
        for (int i = 0; i < RECOVERY_CODE_LENGTH; i++) {
            code.append(i == RECOVERY_CODE_LENGTH / 2 ? "-" : "").append(LETTERS.charAt(random.nextInt(LETTERS.length())));
        }
        return code.toString();
    }

    private String hashOf(String recoveryCode, long userId) {
        return box.hash("recovery\n" + userId + "\n" + recoveryCode);
    }

    /** People type codes with spaces and dashes, as they see them. */
    private static String clean(String code) {
        return code == null ? "" : code.replaceAll("[\\s-]", "").toLowerCase(Locale.ROOT);
    }

    private User lockUser(long userId) {
        return users.findByEmailForUpdate(emailOf(userId)).orElseThrow();
    }

    private String emailOf(long userId) {
        return users.findById(userId).orElseThrow().getEmail();
    }

    private void requireUsable() {
        if (!box.isUsable()) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "TWO_STEP_UNAVAILABLE",
                    "Two-step login doesn't work right now. Try again later.");
        }
    }

    private static ApiException wrongCode() {
        return ApiException.unprocessable("CODE_WRONG", "This code is wrong or was already used. Enter the newest one.");
    }

    private static ApiException alreadyOn() {
        return ApiException.conflict("TWO_STEP_ON", "Two-step login is already on.");
    }

    private static ApiException notOn() {
        return ApiException.conflict("TWO_STEP_OFF", "Two-step login is off.");
    }
}
