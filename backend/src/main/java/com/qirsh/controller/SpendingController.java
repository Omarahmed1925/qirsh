package com.qirsh.controller;

import java.util.List;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.qirsh.dto.MonthSpending;
import com.qirsh.repository.WalletRepository;
import com.qirsh.service.SpendingService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@Tag(name = "Spending")
public class SpendingController {

    record Spending(List<MonthSpending> months) {
    }

    private final SpendingService service;
    private final WalletRepository wallets;

    SpendingController(SpendingService service, WalletRepository wallets) {
        this.service = service;
        this.wallets = wallets;
    }

    @GetMapping("/spending")
    @Operation(summary = "What you sent and received in the last 6 months, newest first",
            description = "Only what moved between people: no added money, no savings jars, and nothing that was reversed. "
                    + "Months start and end in Cairo.")
    Spending spending(@AuthenticationPrincipal Jwt login) {
        return new Spending(service.lastMonths(TransferController.walletOf(login, wallets)));
    }
}
