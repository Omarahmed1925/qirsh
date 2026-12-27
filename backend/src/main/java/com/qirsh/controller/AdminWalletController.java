package com.qirsh.controller;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.qirsh.dto.AdminWalletResponse;
import com.qirsh.dto.WalletChangeRequest;
import com.qirsh.service.WalletFreezeService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;

/** SecurityConfig lets only admins reach /admin/**, so nothing here checks the role again. */
@RestController
@RequestMapping("/admin/wallets")
@Tag(name = "Admin")
public class AdminWalletController {

    private final WalletFreezeService service;

    AdminWalletController(WalletFreezeService service) {
        this.service = service;
    }

    @GetMapping
    @Operation(summary = "One person's wallet", description = "Whether it's frozen, and every time that changed. No balance.")
    AdminWalletResponse find(@RequestParam(defaultValue = "") String email) {
        return service.find(email);
    }

    @PostMapping("/{id}/freeze")
    @Operation(summary = "Freeze a wallet",
            description = "Once this has answered, no payment leaves or reaches the wallet. Admins can still reverse one.")
    AdminWalletResponse freeze(@AuthenticationPrincipal Jwt login, @PathVariable long id,
            @Valid @RequestBody WalletChangeRequest request) {
        return service.freeze(id, request.reason(), Long.parseLong(login.getSubject()));
    }

    @PostMapping("/{id}/unfreeze")
    @Operation(summary = "Unfreeze a wallet")
    AdminWalletResponse unfreeze(@AuthenticationPrincipal Jwt login, @PathVariable long id,
            @Valid @RequestBody WalletChangeRequest request) {
        return service.unfreeze(id, request.reason(), Long.parseLong(login.getSubject()));
    }
}
