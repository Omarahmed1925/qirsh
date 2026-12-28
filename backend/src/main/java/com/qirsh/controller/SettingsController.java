package com.qirsh.controller;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.qirsh.model.Language;
import com.qirsh.service.AuthService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

@RestController
@Tag(name = "Settings")
public class SettingsController {

    record LanguageRequest(@NotNull(message = "Choose a language.") Language language) {
    }

    private final AuthService auth;

    SettingsController(AuthService auth) {
        this.auth = auth;
    }

    @PutMapping("/settings/language")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Choose the language of the emails you get",
            description = "Logging in sets it too, from the Accept-Language header.")
    void setLanguage(@AuthenticationPrincipal Jwt login, @Valid @RequestBody LanguageRequest request) {
        auth.setLanguage(Long.parseLong(login.getSubject()), request.language());
    }
}
