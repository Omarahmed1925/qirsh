package com.qirsh.controller;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.hibernate.validator.constraints.CodePointLength;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.qirsh.dto.PaymentRequestResponse;
import com.qirsh.dto.ReasonRequest;
import com.qirsh.exception.ApiException;
import com.qirsh.repository.WalletRepository;
import com.qirsh.service.AuthService;
import com.qirsh.service.PaymentRequestService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

@RestController
@Tag(name = "Requests")
public class PaymentRequestController {

    record AskRequest(
            @NotBlank(message = "Enter the email of the person you're asking.") String fromEmail,
            @Schema(description = "Whole piasters", example = "5000")
            @NotNull(message = "Enter an amount.")
            @Positive(message = "The amount must be more than zero.")
            @Max(value = TransferController.MAX_AMOUNT, message = "You can ask for at most 1,000,000 EGP at a time.") Long amount,
            @Schema(description = "Both people see it.", example = "Your half of dinner", nullable = true)
            @Pattern(regexp = ReasonRequest.NO_CONTROL_CHARACTERS, message = "Use plain text, without tabs or line breaks.")
            @CodePointLength(max = 140, message = "Use at most 140 characters.") String note) {

        AskRequest {
            note = note == null || note.isBlank() ? null : note.strip();
        }
    }

    record SplitRequest(
            @Schema(description = "The others. You pay a share too.")
            @NotEmpty(message = "Add at least one person.")
            @Size(max = 10, message = "You can split with at most 10 people.")
            List<@NotBlank(message = "Enter an email.") String> fromEmails,
            @Schema(description = "The whole bill, in whole piasters", example = "30000")
            @NotNull(message = "Enter an amount.")
            @Positive(message = "The amount must be more than zero.")
            @Max(value = TransferController.MAX_AMOUNT, message = "You can split at most 1,000,000 EGP at a time.") Long total,
            @Schema(description = "Everyone sees it.", example = "Dinner", nullable = true)
            @Pattern(regexp = ReasonRequest.NO_CONTROL_CHARACTERS, message = "Use plain text, without tabs or line breaks.")
            @CodePointLength(max = 140, message = "Use at most 140 characters.") String note) {

        SplitRequest {
            note = note == null || note.isBlank() ? null : note.strip();
        }
    }

    record RequestList(List<PaymentRequestResponse> toPay, List<PaymentRequestResponse> asked) {
    }

    private final PaymentRequestService service;
    private final WalletRepository wallets;

    PaymentRequestController(PaymentRequestService service, WalletRepository wallets) {
        this.service = service;
        this.wallets = wallets;
    }

    @GetMapping("/requests")
    @Operation(summary = "What others ask you for, and what you ask of others",
            description = "The open ones, and those that ended in the last 7 days. At most the newest 50 of each. A request "
                    + "is open for 30 days.")
    RequestList list(@AuthenticationPrincipal Jwt login) {
        long wallet = walletOf(login);
        return new RequestList(service.toPay(wallet), service.asked(wallet));
    }

    @PostMapping("/requests")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Ask someone for money by email",
            description = "They get an email. No money moves until they pay. The same request again gives the open one.")
    PaymentRequestResponse ask(@AuthenticationPrincipal Jwt login, @Valid @RequestBody AskRequest request) {
        long payer = wallets.findIdByUserEmail(AuthService.normalize(request.fromEmail())).orElseThrow(
                () -> ApiException.notFound("RECIPIENT_NOT_FOUND", "Nobody has an account with this email."));
        return service.ask(walletOf(login), payer, request.amount(), request.note());
    }

    @PostMapping("/requests/split")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Split a bill equally with others",
            description = "Asks each of them for the same share. You keep yours, and the piasters that can't be shared "
                    + "equally. If one of them can't be asked, nobody is. Repeating it gives the requests that are open.")
    PaymentRequestService.Split split(@AuthenticationPrincipal Jwt login, @Valid @RequestBody SplitRequest request) {
        Set<Long> payers = new LinkedHashSet<>();
        for (String email : request.fromEmails()) {
            payers.add(wallets.findIdByUserEmail(AuthService.normalize(email)).orElseThrow(() -> ApiException.notFound(
                    "RECIPIENT_NOT_FOUND", "Nobody has an account with the email " + AuthService.normalize(email) + ".")));
        }
        return service.split(walletOf(login), payers, request.total(), request.note());
    }

    @PostMapping("/requests/{id}/pay")
    @Operation(summary = "Pay what someone asks you for",
            description = "Answers as sending money does: 201 with the transfer, or 202 if the payment waits for a check. "
                    + "Repeating it is safe, because a request can only be paid once.")
    ResponseEntity<Object> pay(@AuthenticationPrincipal Jwt login, @PathVariable long id) {
        long wallet = walletOf(login);
        return TransferController.answerOf(service.pay(id, wallet), wallets);
    }

    @PostMapping("/requests/{id}/decline")
    @Operation(summary = "Say no to a request", description = "Repeating it is safe.")
    PaymentRequestResponse decline(@AuthenticationPrincipal Jwt login, @PathVariable long id) {
        return service.decline(id, walletOf(login));
    }

    @PostMapping("/requests/{id}/cancel")
    @Operation(summary = "Take back a request of yours", description = "Repeating it is safe.")
    PaymentRequestResponse cancel(@AuthenticationPrincipal Jwt login, @PathVariable long id) {
        return service.cancel(id, walletOf(login));
    }

    private long walletOf(Jwt login) {
        return TransferController.walletOf(login, wallets);
    }
}
