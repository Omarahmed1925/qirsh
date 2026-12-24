package com.qirsh.auth;

import java.time.Instant;
import java.util.Locale;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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

    private final UserRepository users;
    private final WalletRepository wallets;
    private final PasswordEncoder passwords;
    private final JwtEncoder jwt;
    private final JwtProperties properties;
    private final String unknownUserHash;

    AuthService(UserRepository users, WalletRepository wallets, PasswordEncoder passwords, JwtEncoder jwt,
            JwtProperties properties) {
        this.users = users;
        this.wallets = wallets;
        this.passwords = passwords;
        this.jwt = jwt;
        this.properties = properties;
        this.unknownUserHash = passwords.encode("no user has this password");
    }

    /** One transaction, so nobody ends up with an account but no wallet. */
    @Transactional
    public Token register(String email, String password) {
        String normalized = normalize(email);
        if (users.existsByEmail(normalized)) {
            throw ApiException.emailTaken();
        }
        User user = users.save(new User(normalized, passwords.encode(password)));
        wallets.save(new Wallet(user));
        return issueToken(user);
    }

    @Transactional(readOnly = true)
    public Token login(String email, String password) {
        User user = users.findByEmail(normalize(email)).orElse(null);
        // Hash even when the email is unknown, so response time doesn't reveal who has an account.
        boolean matches = passwords.matches(password, user == null ? unknownUserHash : user.getPasswordHash());
        if (user == null || !matches) {
            throw ApiException.unauthorized("BAD_CREDENTIALS", "The email or password is wrong.");
        }
        if (!user.isActive()) {
            throw ApiException.unauthorized("ACCOUNT_SUSPENDED", "This account is suspended.");
        }
        return issueToken(user);
    }

    public static String normalize(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private Token issueToken(User user) {
        Instant now = Instant.now();
        var claims = JwtClaimsSet.builder()
                .subject(user.getId().toString())
                .claim("email", user.getEmail())
                .claim("role", user.getRole().name())
                .issuedAt(now)
                .expiresAt(now.plus(properties.ttl()))
                .build();
        var header = JwsHeader.with(MacAlgorithm.HS256).build();
        String token = jwt.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
        return new Token(token, properties.ttl().toSeconds());
    }
}
