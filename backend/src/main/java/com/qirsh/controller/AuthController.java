package com.qirsh.controller;

import java.nio.charset.StandardCharsets;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.qirsh.exception.ApiException;
import com.qirsh.model.Language;
import com.qirsh.service.AuthService;
import com.qirsh.service.AuthService.Link;
import com.qirsh.service.AuthService.Token;
import com.qirsh.service.EmailLimit;
import com.qirsh.util.DeviceName;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

@RestController
@RequestMapping("/auth")
@SecurityRequirements
@Tag(name = "Auth")
public class AuthController {

    private static final int BCRYPT_MAX_BYTES = 72;
    private static final String CODE = "From the authenticator app, or a recovery code. Only for someone with two-step login.";

    /**
     * Only plain ASCII addresses. Anything fancier, such as quotes or letters that look alike, could be read as
     * one address here and as another by a mail library or server. Then a link would go to the wrong inbox.
     * Empty is allowed, because @NotBlank has a better message for it.
     */
    private static final String PLAIN_EMAIL = "|" + "[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]{1,64}"
            + "(\\.[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]{1,64}){0,32}" + "@[A-Za-z0-9-]{1,63}(\\.[A-Za-z0-9-]{1,63}){1,126}";

    record RegisterRequest(
            @NotBlank(message = "Enter your email.")
            @Pattern(regexp = PLAIN_EMAIL, message = "Enter one plain email address, like name@example.com. "
                    + "It can't have spaces, commas, quotes or accents.")
            @Size(max = 254, message = "This email is too long.") String email) {
    }

    record EmailSent(String email) {
    }

    record LinkRequest(String token) {
    }

    record VerifyRequest(String token,
            @NotBlank(message = "Choose a password.")
            @Size(min = 8, message = "Use at least 8 characters.") String password,
            @Schema(description = CODE, nullable = true) String code) {
    }

    record LoginRequest(
            @NotBlank(message = "Enter your email.") String email,
            @NotBlank(message = "Enter your password.") String password,
            @Schema(description = CODE, nullable = true) String code) {
    }

    private final AuthService auth;
    private final EmailLimit emailLimit;

    AuthController(AuthService auth, EmailLimit emailLimit) {
        this.auth = auth;
        this.emailLimit = emailLimit;
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Email a link that opens an account, or gives one a new password",
            description = "The answer is the same whether or not the address already has an account. "
                    + "TOO_MANY_ADDRESSES means that too many different addresses were asked for from one network.")
    EmailSent register(@Valid @RequestBody RegisterRequest request, HttpServletRequest http) {
        emailLimit.count(http.getRemoteAddr(), request.email());
        return new EmailSent(auth.register(request.email(), languageOf(http)));
    }

    @PostMapping("/link")
    @Operation(summary = "See which address a link is for", description = "Doesn't use the link up.")
    Link link(@RequestBody LinkRequest request) {
        return auth.checkLink(request.token());
    }

    @PostMapping("/verify")
    @Operation(summary = "Use a link: choose a password, and log in",
            description = "Opens the account and its wallet if there is none yet. Every earlier login ends.")
    Token verify(@Valid @RequestBody VerifyRequest request, HttpServletRequest http) {
        // BCrypt ignores everything after 72 bytes. A character can take up to 4 bytes, so count bytes.
        if (request.password().getBytes(StandardCharsets.UTF_8).length > BCRYPT_MAX_BYTES) {
            throw ApiException.badRequest("PASSWORD_TOO_LONG", "This password is too long. Use a shorter one.");
        }
        return auth.verify(request.token(), request.password(), request.code(), deviceOf(http), languageOf(http));
    }

    @PostMapping("/login")
    @Operation(summary = "Log in", description = "After 5 wrong passwords from one network, or 50 from "
            + "everywhere, logins for that email are refused for 15 minutes with TOO_MANY_LOGINS. retryAfterSeconds "
            + "says how long is left. A new password ends the wait. CODE_NEEDED means that the password is right, and that "
            + "this account also needs a code. After 5 wrong codes, they are refused for 15 minutes with TOO_MANY_CODES.")
    Token login(@Valid @RequestBody LoginRequest request, HttpServletRequest http) {
        return auth.login(request.email(), request.password(), request.code(), http.getRemoteAddr(), deviceOf(http),
                languageOf(http));
    }

    /** Of the page they use, which the emails to them follow. */
    private static Language languageOf(HttpServletRequest http) {
        return Language.of(http.getHeader(HttpHeaders.ACCEPT_LANGUAGE));
    }

    private static String deviceOf(HttpServletRequest http) {
        return DeviceName.of(http.getHeader(HttpHeaders.USER_AGENT));
    }
}
