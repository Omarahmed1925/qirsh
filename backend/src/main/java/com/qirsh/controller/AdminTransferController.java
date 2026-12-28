package com.qirsh.controller;

import java.util.List;

import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.qirsh.dto.AdminTransferResponse;
import com.qirsh.dto.ReasonRequest;
import com.qirsh.repository.TransferRepository;
import com.qirsh.service.AuthService;
import com.qirsh.service.ReversalService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

/** SecurityConfig lets only admins reach /admin/**, so nothing here checks the role again. */
@RestController
@RequestMapping("/admin/transfers")
@Tag(name = "Admin")
public class AdminTransferController {

    record AdminTransferPage(List<AdminTransferResponse> items, int page, long totalItems, boolean hasMore) {
    }

    private final ReversalService reversals;
    private final TransferRepository transfers;

    AdminTransferController(ReversalService reversals, TransferRepository transfers) {
        this.reversals = reversals;
        this.transfers = transfers;
    }

    @GetMapping
    @Operation(summary = "Everyone's transfers, newest first", description = "With an email, only that person's.")
    AdminTransferPage list(@RequestParam(defaultValue = "") String email,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        var found = transfers.findForAdmin(AuthService.normalize(email), PageRequest.of(page, size));
        return new AdminTransferPage(found.getContent(), page, found.getTotalElements(), found.hasNext());
    }

    @PostMapping("/{id}/reverse")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Move a transfer's money back",
            description = "Makes a new transfer the other way, for at most 30 days. A transfer can be reversed once, so "
                    + "repeating this is safe. Both people get an email.")
    AdminTransferResponse reverse(@AuthenticationPrincipal Jwt login, @PathVariable long id,
            @Valid @RequestBody ReasonRequest request) {
        return reversals.reverse(id, request.reason(), Long.parseLong(login.getSubject()));
    }
}
