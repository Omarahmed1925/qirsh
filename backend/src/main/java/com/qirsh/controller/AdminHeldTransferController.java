package com.qirsh.controller;

import java.util.List;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.qirsh.dto.AdminHeldTransferResponse;
import com.qirsh.service.HeldTransferService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

/** SecurityConfig lets only admins reach /admin/**, so nothing here checks the role again. */
@RestController
@RequestMapping("/admin/held-transfers")
@Tag(name = "Admin")
public class AdminHeldTransferController {

    record AdminHeldTransferPage(List<AdminHeldTransferResponse> items, int page, long totalItems, boolean hasMore) {
    }

    private final HeldTransferService service;

    AdminHeldTransferController(HeldTransferService service) {
        this.service = service;
    }

    @GetMapping
    @Operation(summary = "Everyone's payments that wait for a decision, oldest first")
    AdminHeldTransferPage list(@RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        var found = service.listWaiting(page, size);
        return new AdminHeldTransferPage(found.getContent(), page, found.getTotalElements(), found.hasNext());
    }

    @PostMapping("/{id}/release")
    @Operation(summary = "Send a held payment now",
            description = "Makes a normal transfer. A payment can be decided once, so repeating this is safe.")
    AdminHeldTransferResponse release(@AuthenticationPrincipal Jwt login, @PathVariable long id) {
        return service.release(id, Long.parseLong(login.getSubject()));
    }

    @PostMapping("/{id}/decline")
    @Operation(summary = "Don't send a held payment", description = "No money moves. The sender sees that it wasn't sent.")
    AdminHeldTransferResponse decline(@AuthenticationPrincipal Jwt login, @PathVariable long id) {
        return service.decline(id, Long.parseLong(login.getSubject()));
    }
}
