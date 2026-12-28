package com.qirsh.config;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.qirsh.model.UserStatus;
import com.qirsh.repository.UserRepository;

@Configuration
@EnableConfigurationProperties(JwtConfig.JwtProperties.class)
public class JwtConfig {

    private static final Logger log = LoggerFactory.getLogger(JwtConfig.class);
    private static final int KEY_BYTES = 32;

    /** The claim that says when the account's email was verified, in milliseconds. */
    public static final String VERIFIED_AT = "verified_at";

    @ConfigurationProperties("app.jwt")
    public record JwtProperties(String secret, Duration ttl) {
    }

    @Bean
    SecretKey jwtKey(JwtProperties properties) {
        byte[] key;
        if (properties.secret() == null || properties.secret().isBlank()) {
            log.warn("JWT_SECRET is not set. Using a random key, so everyone is logged out on restart.");
            key = new byte[KEY_BYTES];
            new SecureRandom().nextBytes(key);
        } else {
            key = Base64.getDecoder().decode(properties.secret());
            if (key.length < KEY_BYTES) {
                throw new IllegalStateException("JWT_SECRET must be at least 32 bytes, in Base64.");
            }
        }
        return new SecretKeySpec(key, "HmacSHA256");
    }

    @Bean
    JwtEncoder jwtEncoder(SecretKey jwtKey) {
        return new NimbusJwtEncoder(new ImmutableSecret<>(jwtKey));
    }

    /**
     * Also checks, on every request, that the login wasn't ended, and that the account is still active, was verified at the
     * moment the token says, and still has the token's powers. Otherwise a suspended user could keep moving money until their token expires, and
     * so could whoever used an account before the owner of its address took it over, or an admin who was removed or
     * whose wallet was frozen.
     */
    @Bean
    JwtDecoder jwtDecoder(SecretKey jwtKey, UserRepository users) {
        OAuth2TokenValidator<Jwt> accountIsActive = token ->
                token.getClaim(VERIFIED_AT) instanceof Number verifiedAt && token.getId() != null
                        && users.findRole(Long.parseLong(token.getSubject()), UserStatus.ACTIVE,
                                Instant.ofEpochMilli(verifiedAt.longValue()), UUID.fromString(token.getId()))
                                .map(role -> users.powersOf(Long.parseLong(token.getSubject()), role))
                                .filter(role -> role.name().equals(token.getClaimAsString("role"))).isPresent()
                        ? OAuth2TokenValidatorResult.success()
                        : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(jwtKey).macAlgorithm(MacAlgorithm.HS256).build();
        decoder.setJwtValidator(
                new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefault(), accountIsActive));
        return decoder;
    }
}
