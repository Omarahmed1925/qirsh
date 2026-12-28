package com.qirsh.controller;

import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.qirsh.dto.SecurityResponse;
import com.qirsh.service.AuthService;
import com.qirsh.service.LoginService;
import com.qirsh.service.TwoStepService;
import com.qirsh.service.TwoStepService.Setup;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;

@RestController
@RequestMapping("/security")
@Tag(name = "Security")
public class SecurityController {

    record PasswordRequest(@NotBlank(message = "Enter your password.") String password) {
    }

    record CodeRequest(@NotBlank(message = "Enter the code from your authenticator app.") String code) {
    }

    record PasswordAndCodeRequest(@NotBlank(message = "Enter your password.") String password,
            @NotBlank(message = "Enter the code from your authenticator app.") String code) {
    }

    record RecoveryCodes(List<String> recoveryCodes) {
    }

    private final AuthService auth;
    private final TwoStepService twoStep;
    private final LoginService logins;

    SecurityController(AuthService auth, TwoStepService twoStep, LoginService logins) {
        this.auth = auth;
        this.twoStep = twoStep;
        this.logins = logins;
    }

    @GetMapping
    @Operation(summary = "Whether two-step login is on, and where you are logged in")
    SecurityResponse overview(@AuthenticationPrincipal Jwt login) {
        long user = userOf(login);
        return new SecurityResponse(twoStep.isOn(user), twoStep.recoveryCodesLeft(user),
                logins.list(user, UUID.fromString(login.getId())));
    }

    @PostMapping("/two-step/start")
    @Operation(summary = "Get a secret for an authenticator app",
            description = "Show `link` as a QR code. Nothing changes until a code from the app is confirmed.")
    Setup start(@AuthenticationPrincipal Jwt login, @Valid @RequestBody PasswordRequest request, HttpServletRequest http) {
        auth.requirePassword(userOf(login), request.password(), http.getRemoteAddr());
        return twoStep.start(userOf(login));
    }

    @PostMapping("/two-step/confirm")
    @Operation(summary = "Turn two-step login on with the first code", description = "The recovery codes are shown only this once.")
    RecoveryCodes confirm(@AuthenticationPrincipal Jwt login, @Valid @RequestBody CodeRequest request) {
        return new RecoveryCodes(twoStep.confirm(userOf(login), request.code()));
    }

    @PostMapping("/two-step/recovery-codes")
    @Operation(summary = "Get new recovery codes", description = "The old ones stop working.")
    RecoveryCodes newCodes(@AuthenticationPrincipal Jwt login, @Valid @RequestBody PasswordAndCodeRequest request,
            HttpServletRequest http) {
        auth.requirePasswordAndCode(userOf(login), request.password(), request.code(), http.getRemoteAddr());
        return new RecoveryCodes(twoStep.replaceRecoveryCodes(userOf(login)));
    }

    @PostMapping("/two-step/stop")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Turn two-step login off")
    void stop(@AuthenticationPrincipal Jwt login, @Valid @RequestBody PasswordAndCodeRequest request, HttpServletRequest http) {
        auth.requirePasswordAndCode(userOf(login), request.password(), request.code(), http.getRemoteAddr());
        twoStep.stop(userOf(login));
    }

    @PostMapping("/logins/{id}/end")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Log out on one device", description = "Also the one that asks: its id is the token's `jti`. Repeating it is safe.")
    void end(@AuthenticationPrincipal Jwt login, @PathVariable UUID id) {
        logins.end(id, userOf(login));
    }

    @PostMapping("/logins/end-others")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Log out everywhere else")
    void endOthers(@AuthenticationPrincipal Jwt login) {
        logins.endOthers(userOf(login), UUID.fromString(login.getId()));
    }

    private static long userOf(Jwt login) {
        return Long.parseLong(login.getSubject());
    }
}
