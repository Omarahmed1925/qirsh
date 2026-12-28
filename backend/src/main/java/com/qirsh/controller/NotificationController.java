package com.qirsh.controller;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.qirsh.repository.WalletRepository;
import com.qirsh.service.NotificationService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@Tag(name = "Notifications")
public class NotificationController {

    private final NotificationService service;
    private final WalletRepository wallets;

    NotificationController(NotificationService service, WalletRepository wallets) {
        this.service = service;
        this.wallets = wallets;
    }

    @GetMapping("/notifications")
    @Operation(summary = "What happened to your wallet, the newest 50", description = "`unread` counts the older ones too.")
    NotificationService.Newest newest(@AuthenticationPrincipal Jwt login) {
        return service.newest(TransferController.walletOf(login, wallets));
    }

    @PostMapping("/notifications/{id}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Mark this notification and all older ones as read", description = "Repeating it is safe.")
    void read(@AuthenticationPrincipal Jwt login, @PathVariable long id) {
        service.markRead(TransferController.walletOf(login, wallets), id);
    }
}
