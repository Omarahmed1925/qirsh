package com.qirsh.controller;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.qirsh.exception.ApiException;
import com.qirsh.model.WalletStatus;
import com.qirsh.repository.WalletRepository;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@Tag(name = "Wallet")
public class WalletController {

    record WalletResponse(long id, String email, String currency,
            @Schema(description = "Whole piasters", example = "50000") long balance, WalletStatus status) {
    }

    private final WalletRepository wallets;

    WalletController(WalletRepository wallets) {
        this.wallets = wallets;
    }

    @GetMapping("/wallets/me")
    @Operation(summary = "Your wallet and its balance")
    WalletResponse mine(@AuthenticationPrincipal Jwt login) {
        return wallets.findByUserId(Long.parseLong(login.getSubject()))
                .map(w -> new WalletResponse(w.getId(), login.getClaimAsString("email"), w.getCurrency(),
                        w.getBalance(), w.getStatus()))
                .orElseThrow(() -> ApiException.notFound("WALLET_NOT_FOUND", "This account has no wallet."));
    }
}
