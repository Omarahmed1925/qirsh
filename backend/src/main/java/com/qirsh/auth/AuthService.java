package com.qirsh.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.Locale;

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

import com.qirsh.auth.JwtConfig.JwtProperties;
import com.qirsh.common.ApiException;
import com.qirsh.user.User;
import com.qirsh.user.UserRepository;
import com.qirsh.wallet.Wallet;
import com.qirsh.wallet.WalletRepository;

@Service
public class AuthService {

    public record Token(String accessToken, long expiresInSeconds) {
    }

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    private static final Duration LINK_WORKS_FOR = Duration.ofHours(24);
    private static final Duration BETWEEN_EMAILS = Duration.ofMinutes(1);
    private static final int EMAILS_PER_DAY = 5;
    private static final int TOKEN_BYTES = 32;

    private final SecureRandom random = new SecureRandom();
    private final UserRepository users;
    private final WalletRepository wallets;
    private final SentEmailRepository emails;
    private final Mailer mailer;
    private final TransactionTemplate transaction;
    private final PasswordEncoder passwords;
    private final JwtEncoder jwt;
    private final JwtProperties properties;
    private final String unknownUserHash;

    AuthService(UserRepository users, WalletRepository wallets, SentEmailRepository emails, Mailer mailer,
            TransactionTemplate transaction, PasswordEncoder passwords, JwtEncoder jwt, JwtProperties properties) {
        this.users = users;
        this.wallets = wallets;
        this.emails = emails;
        this.mailer = mailer;
        this.transaction = transaction;
        this.passwords = passwords;
        this.jwt = jwt;
        this.properties = properties;
        this.unknownUserHash = passwords.encode("no user has this password");
    }

    /**
     * Emails a link that opens an account, or "you already have one". The caller can't tell which, so nobody can
     * use this to find out who has an account. Returns the address the email went to.
     */
    public String register(String email) {
        String address = normalize(email);
        String token = newToken();
        // Recorded before sending, so two requests at once can't both send. The mail server is slow, so we
        // don't hold a database connection while we wait for it.
        SentEmail record = transaction.execute(tx -> recordEmail(address, token));
        try {
            if (record.hasLink()) {
                mailer.sendLink(address, token);
            } else {
                mailer.sendAlreadyHasWallet(address);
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
        var today = emails.findByEmailAndSentAtAfter(address, now.minus(Duration.ofDays(1)));
        if (today.size() >= EMAILS_PER_DAY
                || today.stream().anyMatch(e -> e.getSentAt().isAfter(now.minus(BETWEEN_EMAILS)))) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_EMAILS",
                    "We already sent an email. Check your inbox and spam, or try again later.");
        }
        boolean hasAccount = users.existsByEmailAndEmailVerifiedAtIsNotNull(address);
        return emails.save(new SentEmail(address, hasAccount ? null : hash(token), now));
    }

    /** Returns the address a link is for. Changes nothing, because mail scanners open links too. */
    @Transactional(readOnly = true)
    public String checkLink(String token) {
        SentEmail link = findLink(token);
        requireUsable(link);
        return link.getEmail();
    }

    /**
     * Uses a link: opens the account and its wallet, or takes over an account whose address was never checked.
     * That one keeps its wallet and gets the new password.
     */
    public Token verify(String token, String password) {
        User user = transaction.execute(tx -> {
            SentEmail link = findLink(token);
            // Of two requests for one address, the second waits here and then finds the link used.
            emails.lockAddress(link.getEmail());
            requireUsable(link);
            // The user is locked too: saving writes the whole row, and must not undo a suspension made meanwhile.
            User owner = users.findByEmailForUpdate(link.getEmail()).orElse(null);
            boolean isNew = owner == null;
            if (isNew) {
                owner = new User(link.getEmail());
            }
            // Milliseconds, so the login token can carry this exact moment. See issueToken.
            owner.verify(passwords.encode(password), Instant.now().truncatedTo(ChronoUnit.MILLIS));
            if (isNew) {
                wallets.save(new Wallet(users.save(owner)));
            }
            return owner;
        });
        return logIn(user);
    }

    private SentEmail findLink(String token) {
        return emails.findByTokenHash(hash(token == null ? "" : token)).orElseThrow(
                () -> ApiException.unprocessable("LINK_INVALID", "This link doesn't work. Get a new one."));
    }

    /** One used link ends all links for its address, so a verified address means this link is over. */
    private void requireUsable(SentEmail link) {
        if (users.existsByEmailAndEmailVerifiedAtIsNotNull(link.getEmail())) {
            throw ApiException.unprocessable("LINK_USED", "This link was already used. Log in.");
        }
        if (link.getSentAt().plus(LINK_WORKS_FOR).isBefore(Instant.now())) {
            throw ApiException.unprocessable("LINK_EXPIRED", "This link has expired. Get a new one.");
        }
    }

    @Transactional(readOnly = true)
    public Token login(String email, String password) {
        User user = users.findByEmail(normalize(email)).orElse(null);
        // Hash even when the email is unknown, so response time doesn't reveal who has an account.
        boolean matches = passwords.matches(password, user == null ? unknownUserHash : user.getPasswordHash());
        if (user == null || !matches) {
            throw ApiException.unauthorized("BAD_CREDENTIALS", "The email or password is wrong.");
        }
        return logIn(user);
    }

    private Token logIn(User user) {
        if (!user.isActive()) {
            throw ApiException.unauthorized("ACCOUNT_SUSPENDED", "This account is suspended.");
        }
        if (user.getEmailVerifiedAt() == null) {
            throw ApiException.unauthorized("EMAIL_NOT_VERIFIED", "We need to check that this email is yours.");
        }
        return issueToken(user);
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

    private static String hash(String token) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private Token issueToken(User user) {
        Instant now = Instant.now();
        var claims = JwtClaimsSet.builder()
                .subject(user.getId().toString())
                .claim("email", user.getEmail())
                .claim("role", user.getRole().name())
                // Checked on every request, so a token from before the address was verified never works.
                .claim(JwtConfig.VERIFIED_AT, user.getEmailVerifiedAt().toEpochMilli())
                .issuedAt(now)
                .expiresAt(now.plus(properties.ttl()))
                .build();
        var header = JwsHeader.with(MacAlgorithm.HS256).build();
        String token = jwt.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
        return new Token(token, properties.ttl().toSeconds());
    }
}
