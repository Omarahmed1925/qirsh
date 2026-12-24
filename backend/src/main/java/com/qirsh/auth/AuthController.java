package com.qirsh.auth;

import java.nio.charset.StandardCharsets;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.qirsh.auth.AuthService.Token;
import com.qirsh.common.ApiException;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@RestController
@RequestMapping("/auth")
@SecurityRequirements
@Tag(name = "Auth")
class AuthController {

    private static final int BCRYPT_MAX_BYTES = 72;

    record RegisterRequest(
            @NotBlank(message = "Enter your email.")
            @Email(message = "This doesn't look like an email address.")
            @Size(max = 254, message = "This email is too long.") String email,
            @NotBlank(message = "Choose a password.")
            @Size(min = 8, message = "Use at least 8 characters.") String password) {
    }

    record LoginRequest(
            @NotBlank(message = "Enter your email.") String email,
            @NotBlank(message = "Enter your password.") String password) {
    }

    private final AuthService auth;

    AuthController(AuthService auth) {
        this.auth = auth;
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Create an account and its wallet, and log in")
    Token register(@Valid @RequestBody RegisterRequest request) {
        // BCrypt ignores everything after 72 bytes. A character can take up to 4 bytes, so count bytes.
        if (request.password().getBytes(StandardCharsets.UTF_8).length > BCRYPT_MAX_BYTES) {
            throw ApiException.badRequest("PASSWORD_TOO_LONG", "This password is too long. Use a shorter one.");
        }
        return auth.register(request.email(), request.password());
    }

    @PostMapping("/login")
    @Operation(summary = "Log in")
    Token login(@Valid @RequestBody LoginRequest request) {
        return auth.login(request.email(), request.password());
    }
}
