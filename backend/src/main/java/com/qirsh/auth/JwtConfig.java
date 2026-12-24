package com.qirsh.auth;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

import com.nimbusds.jose.jwk.source.ImmutableSecret;

@Configuration
@EnableConfigurationProperties(JwtConfig.JwtProperties.class)
class JwtConfig {

    private static final Logger log = LoggerFactory.getLogger(JwtConfig.class);
    private static final int KEY_BYTES = 32;

    @ConfigurationProperties("app.jwt")
    record JwtProperties(String secret, Duration ttl) {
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

    @Bean
    JwtDecoder jwtDecoder(SecretKey jwtKey) {
        return NimbusJwtDecoder.withSecretKey(jwtKey).macAlgorithm(MacAlgorithm.HS256).build();
    }
}
