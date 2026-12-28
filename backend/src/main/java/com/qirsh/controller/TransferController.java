package com.qirsh.controller;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.hibernate.validator.constraints.CodePointLength;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.qirsh.dto.HeldTransferResponse;
import com.qirsh.dto.ReasonRequest;
import com.qirsh.dto.TransferResponse;
import com.qirsh.dto.TransferResponse.Kind;
import com.qirsh.exception.ApiException;
import com.qirsh.model.HeldStatus;
import com.qirsh.model.Jar;
import com.qirsh.model.Transfer;
import com.qirsh.model.Wallet;
import com.qirsh.repository.JarRepository;
import com.qirsh.repository.TransferRepository;
import com.qirsh.repository.WalletRepository;
import com.qirsh.service.AuthService;
import com.qirsh.service.HeldTransferService;
import com.qirsh.service.HeldTransferService.Sent;
import com.qirsh.service.TransferService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;

/** The wallet always comes from the login token, never from the request. */
@RestController
@Tag(name = "Transfers")
public class TransferController {

    static final long MAX_AMOUNT = 100_000_000; // 1,000,000 EGP

    record TransferRequest(
            @NotBlank(message = "Enter the email of the person you're paying.") String toEmail,
            @Schema(description = "Whole piasters", example = "15000")
            @NotNull(message = "Enter an amount.")
            @Positive(message = "The amount must be more than zero.")
            @Max(value = MAX_AMOUNT, message = "You can move at most 1,000,000 EGP at a time.") Long amount,
            @Schema(description = "Both people see it. Admins don't.", example = "Rent for December", nullable = true)
            @Pattern(regexp = ReasonRequest.NO_CONTROL_CHARACTERS, message = "Use plain text, without tabs or line breaks.")
            @CodePointLength(max = 140, message = "Use at most 140 characters.") String note) {

        TransferRequest {
            note = note == null || note.isBlank() ? null : note.strip();
        }
    }

    record TopUpRequest(
            @Schema(description = "Whole piasters", example = "50000")
            @NotNull(message = "Enter an amount.")
            @Positive(message = "The amount must be more than zero.")
            @Max(value = MAX_AMOUNT, message = "You can move at most 1,000,000 EGP at a time.") Long amount) {
    }

    record TransferPage(List<TransferResponse> items, int page, long totalItems, boolean hasMore) {
    }

    record People(List<String> emails) {
    }

    record HeldTransferList(List<HeldTransferResponse> items, boolean hasMore) {
    }

    private final TransferService service;
    private final HeldTransferService heldTransfers;
    private final TransferRepository transfers;
    private final WalletRepository wallets;
    private final JarRepository jars;

    TransferController(TransferService service, HeldTransferService heldTransfers, TransferRepository transfers,
            WalletRepository wallets, JarRepository jars) {
        this.service = service;
        this.heldTransfers = heldTransfers;
        this.transfers = transfers;
        this.wallets = wallets;
        this.jars = jars;
    }

    @PostMapping("/transfers")
    @Operation(summary = "Send money to someone by email",
            description = "Repeat a request with the same Idempotency-Key and the money still moves only once. An unusual "
                    + "payment is held until someone has checked it. Repeating it then says what became of it.")
    @ApiResponse(responseCode = "201", description = "The money moved",
            content = @Content(schema = @Schema(implementation = TransferResponse.class)))
    @ApiResponse(responseCode = "202", description = "The payment waits for a check, and no money has moved",
            content = @Content(schema = @Schema(implementation = HeldTransferResponse.class)))
    @ApiResponse(responseCode = "200", description = "The payment ended without moving any money. status says how",
            content = @Content(schema = @Schema(implementation = HeldTransferResponse.class)))
    ResponseEntity<Object> send(@AuthenticationPrincipal Jwt login,
            @RequestHeader("Idempotency-Key") UUID idempotencyKey,
            @Valid @RequestBody TransferRequest request) {
        String toEmail = AuthService.normalize(request.toEmail());
        long to = wallets.findIdByUserEmail(toEmail).orElseThrow(
                () -> ApiException.notFound("RECIPIENT_NOT_FOUND", "Nobody has an account with this email."));
        return answerOf(heldTransfers.send(walletOf(login), to, request.amount(), idempotencyKey, request.note()), toEmail);
    }

    /** For a payment that names a wallet and not an email. */
    static ResponseEntity<Object> answerOf(Sent sent, WalletRepository wallets) {
        long to = sent.transfer() != null ? sent.transfer().getTo().getId() : sent.held().getToWalletId();
        return answerOf(sent, wallets.findEmailById(to));
    }

    private static ResponseEntity<Object> answerOf(Sent sent, String toEmail) {
        if (sent.transfer() != null) {
            return ResponseEntity.status(HttpStatus.CREATED)
                    .body(TransferResponse.of(sent.transfer(), Kind.SENT, toEmail));
        }
        boolean waits = sent.held().getStatus() == HeldStatus.HELD;
        return ResponseEntity.status(waits ? HttpStatus.ACCEPTED : HttpStatus.OK)
                .body(HeldTransferResponse.of(sent.held(), toEmail));
    }

    @PostMapping("/wallets/me/top-up")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Add money to your wallet",
            description = "Play money: a transfer from the system wallet, with no payment provider behind it.")
    TransferResponse topUp(@AuthenticationPrincipal Jwt login,
            @RequestHeader("Idempotency-Key") UUID idempotencyKey,
            @Valid @RequestBody TopUpRequest request) {
        long system = wallets.findSystemWalletId().orElseThrow();
        Transfer transfer = service.transfer(system, walletOf(login), request.amount(), idempotencyKey);
        return TransferResponse.of(transfer, Kind.TOP_UP, null);
    }

    @GetMapping("/transfers")
    @Operation(summary = "Your transfers, newest first")
    TransferPage list(@AuthenticationPrincipal Jwt login,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        long walletId = walletOf(login);
        var found = transfers.findForWallet(walletId, PageRequest.of(page, size));
        List<Long> others = found.stream().flatMap(t -> Stream.of(t.getFrom(), t.getTo())).map(Wallet::getId).toList();
        Map<Long, String> jarNames = jars.findAllById(others).stream().collect(Collectors.toMap(Jar::getId, Jar::getName));
        return new TransferPage(found.map(t -> TransferResponse.of(t, walletId, jarNames)).getContent(),
                page, found.getTotalElements(), found.hasNext());
    }

    @GetMapping("/transfers/people")
    @Operation(summary = "The emails of the people you pay often",
            description = "At most 3 that you paid at least twice in the last 90 days, most often first. Payments that were "
                    + "reversed don't count.")
    People people(@AuthenticationPrincipal Jwt login) {
        return new People(transfers.findPaidOften(walletOf(login), Instant.now().minus(Duration.ofDays(90)), Limit.of(3)));
    }

    @GetMapping("/transfers/held")
    @Operation(summary = "Your payments that were held, newest first",
            description = "Those that wait for a check, and those declined or expired in the last 7 days. At most the "
                    + "newest 50.")
    HeldTransferList listHeld(@AuthenticationPrincipal Jwt login) {
        var found = heldTransfers.listForSender(walletOf(login));
        return new HeldTransferList(found.getContent(), found.hasNext());
    }

    @PostMapping("/transfers/held/{id}/cancel")
    @Operation(summary = "Cancel one of your payments that waits for a check",
            description = "No money moves. Repeating it is safe. ALREADY_DECIDED means that it was too late.")
    HeldTransferResponse cancel(@AuthenticationPrincipal Jwt login, @PathVariable long id) {
        return heldTransfers.cancel(id, walletOf(login));
    }

    private long walletOf(Jwt login) {
        return walletOf(login, wallets);
    }

    static long walletOf(Jwt login, WalletRepository wallets) {
        return wallets.findIdByUserId(Long.parseLong(login.getSubject())).orElseThrow(
                () -> ApiException.notFound("WALLET_NOT_FOUND", "This account has no wallet."));
    }
}
