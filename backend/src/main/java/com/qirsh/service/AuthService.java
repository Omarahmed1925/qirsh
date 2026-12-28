package com.qirsh.service;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

import javax.crypto.Mac;
import javax.crypto.SecretKey;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.mail.MailException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.qirsh.config.JwtConfig;
import com.qirsh.config.JwtConfig.JwtProperties;
import com.qirsh.exception.ApiException;
import com.qirsh.model.Language;
import com.qirsh.model.LoginAttempts;
import com.qirsh.model.SentEmail;
import com.qirsh.model.User;
import com.qirsh.model.Wallet;
import com.qirsh.repository.LoginAttemptsRepository;
import com.qirsh.repository.SentEmailRepository;
import com.qirsh.repository.UserRepository;
import com.qirsh.repository.WalletRepository;
import com.qirsh.service.TwoStepService.Asked;
import com.qirsh.util.NetworkPlace;
import com.qirsh.util.WaitTime;

@Service
public class AuthService {

    /** Who a link is for. {@code hasWallet} means that it gives that wallet a new password, and {@code needsCode} that
     * this takes a code from an authenticator app. */
    public record Link(String email, boolean hasWallet, boolean needsCode) {
    }

    public record Token(String accessToken, long expiresInSeconds) {
    }

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    private static final Duration LINK_WORKS_FOR = Duration.ofHours(24);
    private static final Duration BETWEEN_EMAILS = Duration.ofMinutes(1);
    private static final Duration A_DAY = Duration.ofDays(1);
    private static final int EMAILS_PER_DAY = 5;
    private static final int TOKEN_BYTES = 32;

    private final SecureRandom random = new SecureRandom();
    private final UserRepository users;
    private final WalletRepository wallets;
    private final SentEmailRepository emails;
    private final LoginAttemptsRepository attempts;
    private final ScheduledPaymentService planned;
    private final TwoStepService twoStep;
    private final LoginService logins;
    private final Mailer mailer;
    private final TransactionTemplate transaction;
    private final PasswordEncoder passwords;
    private final JwtEncoder jwt;
    private final JwtProperties properties;
    private final SecretKey key;
    private final String unknownUserHash;

    AuthService(UserRepository users, WalletRepository wallets, SentEmailRepository emails,
            LoginAttemptsRepository attempts, ScheduledPaymentService planned, TwoStepService twoStep,
            LoginService logins, Mailer mailer, TransactionTemplate transaction, PasswordEncoder passwords, JwtEncoder jwt, JwtProperties properties, SecretKey key) {
        this.users = users;
        this.wallets = wallets;
        this.emails = emails;
        this.attempts = attempts;
        this.planned = planned;
        this.twoStep = twoStep;
        this.logins = logins;
        this.mailer = mailer;
        this.transaction = transaction;
        this.passwords = passwords;
        this.jwt = jwt;
        this.properties = properties;
        this.key = key;
        this.unknownUserHash = passwords.encode("no user has this password");
    }

    /**
     * Emails a link that opens an account, or gives the one that is there a new password. The caller can't tell which,
     * so nobody can use this to find out who has an account. Returns the address the email went to. The language is for a new
     * account: a stranger can ask for this email too, so an owner gets it in their own.
     */
    public String register(String email, Language language) {
        String address = normalize(email);
        String token = newToken();
        // Recorded before sending, so two requests at once can't both send. The mail server is slow, so we
        // don't hold a database connection while we wait for it.
        SentEmail record = transaction.execute(tx -> recordEmail(address, token));
        try {
            User owner = users.findByEmail(address).filter(user -> user.getEmailVerifiedAt() != null).orElse(null);
            if (owner != null) {
                mailer.sendNewPasswordLink(address, token, owner.getLanguage());
            } else {
                mailer.sendLink(address, token, language);
            }
        } catch (MailException e) {
            log.warn("An email wasn't sent: {}", Mailer.describe(e));
            // It wasn't sent, so it doesn't count towards the limit.
            emails.delete(record);
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "EMAIL_NOT_SENT",
                    "We couldn't send the email. Try again.");
        }
        return address;
    }

    private SentEmail recordEmail(String address, String token) {
        emails.lockAddress(address);
        Instant now = Instant.now();
        List<Instant> today = emails.findByEmailAndSentAtAfter(address, now.minus(A_DAY)).stream()
                .map(SentEmail::getSentAt).sorted().toList();
        // The next email may go out a minute after the last one, and once fewer than five are from the last 24 hours.
        Instant next = today.isEmpty() ? now : today.getLast().plus(BETWEEN_EMAILS);
        if (today.size() >= EMAILS_PER_DAY) {
            Instant roomAgain = today.get(today.size() - EMAILS_PER_DAY).plus(A_DAY);
            next = roomAgain.isAfter(next) ? roomAgain : next;
        }
        if (next.isAfter(now)) {
            Duration wait = Duration.between(now, next);
            throw ApiException.tooManyRequests("TOO_MANY_EMAILS",
                    "We already sent an email. Check your inbox and spam, or try again in " + WaitTime.inWords(wait) + ".",
                    WaitTime.seconds(wait));
        }
        return emails.save(new SentEmail(address, hash(token), now));
    }

    /** Changes nothing, because mail scanners open links too. */
    @Transactional(readOnly = true)
    public Link checkLink(String token) {
        SentEmail link = findLink(token);
        User owner = users.findByEmail(link.getEmail()).orElse(null);
        requireUsable(link, owner);
        return new Link(link.getEmail(), owner != null && owner.getEmailVerifiedAt() != null,
                owner != null && twoStep.guardsNewPassword(owner.getId()));
    }

    /**
     * Uses a link: opens the account and its wallet, or gives the account that is there a new password. That one keeps
     * its wallet, and every login from before ends. If it has two-step login, that takes a code too: otherwise whoever got
     * into the inbox would need nothing else.
     */
    public Token verify(String token, String password, String code, String device, Language language) {
        requireCodeForLink(token, code);
        User user = transaction.execute(tx -> {
            SentEmail link = findLink(token);
            // Of two requests for one address, the second waits here and then finds the link used.
            emails.lockAddress(link.getEmail());
            // The user is locked too: saving writes the whole row, and must not undo a suspension made meanwhile.
            User owner = users.findByEmailForUpdate(link.getEmail()).orElse(null);
            requireUsable(link, owner);
            boolean isNew = owner == null;
            if (isNew) {
                owner = new User(link.getEmail());
            }
            // Milliseconds, so the login token can carry this exact moment. See issueToken.
            owner.verify(passwords.encode(password), Instant.now().truncatedTo(ChronoUnit.MILLIS));
            owner.setLanguage(language);
            if (isNew) {
                wallets.save(new Wallet(users.save(owner)));
            } else {
                planned.stopAllOf(owner.getId(), owner.getEmail());
                logins.endAll(owner.getId());
                twoStep.undoIfNew(owner.getId());
            }
            clear(hash(link.getEmail())); // The counts per place end by themselves: see placeHash.
            return owner;
        });
        requireUsable(user);
        return issueToken(user, device);
    }

    private void requireCodeForLink(String token, String code) {
        SentEmail link = findLink(token);
        User owner = users.findByEmail(link.getEmail()).orElse(null);
        requireUsable(link, owner);
        if (owner != null && twoStep.guardsNewPassword(owner.getId())) {
            twoStep.requireCode(owner, code, Asked.NEW_PASSWORD);
        }
    }

    private SentEmail findLink(String token) {
        return emails.findByTokenHash(hash(token == null ? "" : token)).orElseThrow(
                () -> ApiException.unprocessable("LINK_INVALID", "This link doesn't work. Get a new one."));
    }

    /** One used link ends all links that were sent to its address before. */
    private static void requireUsable(SentEmail link, User owner) {
        Instant lastUsed = owner == null ? null : owner.getEmailVerifiedAt();
        if (lastUsed != null && !link.getSentAt().isAfter(lastUsed)) {
            throw ApiException.unprocessable("LINK_USED", "This link was already used. Log in.");
        }
        if (link.getSentAt().plus(LINK_WORKS_FOR).isBefore(Instant.now())) {
            throw ApiException.unprocessable("LINK_EXPIRED", "This link has expired. Get a new one.");
        }
    }

    /** The code is only asked for once the password is right, so nobody learns who has two-step login. */
    public Token login(String email, String password, String code, String ip, String device, Language language) {
        String address = normalize(email);
        User user = users.findByEmail(address).orElse(null);
        if (!isPassword(address, user, password, ip)) {
            throw ApiException.unauthorized("BAD_CREDENTIALS", "The email or password is wrong.");
        }
        requireUsable(user);
        twoStep.requireCode(user, code, Asked.LOGIN);
        setLanguage(user.getId(), language);
        return issueToken(user, device);
    }

    public void setLanguage(long userId, Language language) {
        transaction.executeWithoutResult(tx -> users.setLanguage(userId, language));
    }

    /** For what someone who finds an open login must not be able to do. */
    public void requirePassword(long userId, String password, String ip) {
        User user = users.findById(userId).orElseThrow();
        if (!isPassword(user.getEmail(), user, password, ip)) {
            throw ApiException.unprocessable("PASSWORD_WRONG", "This isn't your password.");
        }
    }

    public void requirePasswordAndCode(long userId, String password, String code, String ip) {
        requirePassword(userId, password, ip);
        twoStep.requireCode(users.findById(userId).orElseThrow(), code, Asked.SETTINGS);
    }

    /**
     * Not one transaction: the count has to stay when the password is wrong, and BCrypt is slow, so we don't hold a
     * database connection while it runs.
     */
    private boolean isPassword(String address, User user, String password, String ip) {
        String everywhere = hash(address);
        String place = placeHash(address, user, ip);
        // Counted as wrong before checking, so of many guesses at once only the allowed number is checked.
        Runnable requireNoWait = transaction.execute(tx -> countAsWrong(everywhere, place));
        // Hash even when the email is unknown, so response time doesn't reveal who has an account.
        boolean matches = passwords.matches(password, user == null ? unknownUserHash : user.getPasswordHash());
        if (user == null || !matches) {
            requireNoWait.run();
            return false;
        }
        transaction.executeWithoutResult(tx -> {
            clear(everywhere);
            clear(place);
        });
        return true;
    }

    /** Returns a check that refuses if the next login has to wait. Both rows are always locked in the same order. */
    private Runnable countAsWrong(String everywhere, String place) {
        LoginAttempts all = lockAttempts(everywhere);
        LoginAttempts here = lockAttempts(place);
        Runnable requireNoWait = () -> {
            requireNoWait(here, LoginAttempts.FROM_ONE_PLACE);
            requireNoWait(all, LoginAttempts.FROM_EVERYWHERE);
        };
        requireNoWait.run();
        Instant now = Instant.now();
        for (LoginAttempts tries : List.of(all, here)) {
            tries.addWrongPassword(now);
            attempts.save(tries);
        }
        return requireNoWait;
    }

    private LoginAttempts lockAttempts(String hash) {
        attempts.lock(hash);
        return attempts.findById(hash).orElseGet(() -> new LoginAttempts(hash));
    }

    private void clear(String hash) {
        attempts.lock(hash);
        attempts.deleteById(hash);
    }

    /**
     * Names one email's tries from one place. An IP address is personal data and easy to guess from a plain hash, so this
     * one needs our key. The moment of the last new password is part of it, so choosing one ends the wait everywhere.
     */
    private String placeHash(String address, User user, String ip) {
        Instant since = user == null ? null : user.getEmailVerifiedAt();
        String text = String.join("\n", "login", NetworkPlace.keyOf(NetworkPlace.parse(ip)),
                since == null ? "" : since.toString(), address);
        try {
            Mac mac = Mac.getInstance(key.getAlgorithm());
            mac.init(key);
            return HexFormat.of().formatHex(mac.doFinal(text.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void requireNoWait(LoginAttempts tries, int most) {
        Instant now = Instant.now();
        if (tries.mustWait(most, now)) {
            long seconds = tries.secondsLeft(now);
            long minutes = Math.ceilDiv(seconds, 60);
            throw ApiException.tooManyRequests("TOO_MANY_LOGINS", "Too many wrong passwords. Try again in "
                    + (minutes == 1 ? "1 minute." : minutes + " minutes."), seconds);
        }
    }

    private static void requireUsable(User user) {
        if (!user.isActive()) {
            throw ApiException.unauthorized("ACCOUNT_SUSPENDED", "This account is suspended.");
        }
        if (user.getEmailVerifiedAt() == null) {
            throw ApiException.unauthorized("EMAIL_NOT_VERIFIED", "We need to check that this email is yours.");
        }
    }

    public static String normalize(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private String newToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);
        // Hex, because some mail apps leave a "-" or "_" at the end of a link out of it.
        return HexFormat.of().formatHex(bytes);
    }

    private static String hash(String text) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private Token issueToken(User user, String device) {
        Instant now = Instant.now();
        Instant end = now.plus(properties.ttl());
        var claims = JwtClaimsSet.builder()
                // Checked on every request too, so a login can be ended.
                .id(logins.open(user.getId(), device, now, end).toString())
                .subject(user.getId().toString())
                .claim("email", user.getEmail())
                .claim("role", users.powersOf(user.getId(), user.getRole()).name())
                // Checked on every request, so a token from before the address was verified never works.
                .claim(JwtConfig.VERIFIED_AT, user.getEmailVerifiedAt().toEpochMilli())
                .issuedAt(now)
                .expiresAt(end)
                .build();
        var header = JwsHeader.with(MacAlgorithm.HS256).build();
        String token = jwt.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
        return new Token(token, properties.ttl().toSeconds());
    }
}
