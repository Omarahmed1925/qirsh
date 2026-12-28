package com.qirsh.controller;

import java.time.LocalDate;
import java.util.List;

import org.hibernate.validator.constraints.CodePointLength;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.qirsh.dto.ReasonRequest;
import com.qirsh.dto.ScheduledPaymentResponse;
import com.qirsh.exception.ApiException;
import com.qirsh.model.Repeats;
import com.qirsh.repository.WalletRepository;
import com.qirsh.service.AuthService;
import com.qirsh.service.ScheduledPaymentService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;

@RestController
@Tag(name = "Planned payments")
public class ScheduledPaymentController {

    record PlanRequest(
            @NotBlank(message = "Enter the email of the person you're paying.") String toEmail,
            @Schema(description = "Whole piasters", example = "50000")
            @NotNull(message = "Enter an amount.")
            @Positive(message = "The amount must be more than zero.")
            @Max(value = TransferController.MAX_AMOUNT, message = "You can send at most 1,000,000 EGP at a time.") Long amount,
            @Schema(description = "Both people see it.", example = "Rent", nullable = true)
            @Pattern(regexp = ReasonRequest.NO_CONTROL_CHARACTERS, message = "Use plain text, without tabs or line breaks.")
            @CodePointLength(max = 140, message = "Use at most 140 characters.") String note,
            @NotNull(message = "Choose how often.") Repeats repeats,
            @Schema(description = "The first day, in Cairo: from tomorrow to a year from now")
            @NotNull(message = "Choose a day.") LocalDate firstOn) {

        PlanRequest {
            note = note == null || note.isBlank() ? null : note.strip();
        }
    }

    record PlannedList(List<ScheduledPaymentResponse> items) {
    }

    private final ScheduledPaymentService service;
    private final WalletRepository wallets;

    ScheduledPaymentController(ScheduledPaymentService service, WalletRepository wallets) {
        this.service = service;
        this.wallets = wallets;
    }

    @GetMapping("/scheduled-payments")
    @Operation(summary = "What you planned to pay, the next one first")
    PlannedList list(@AuthenticationPrincipal Jwt login) {
        return new PlannedList(service.list(walletOf(login)));
    }

    @PostMapping("/scheduled-payments")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Plan a payment",
            description = "Paid from 8 in the morning in Cairo, as any other payment, and you get an email. One that can't be "
                    + "paid on its day is left out. The same plan again gives the one there is.")
    ScheduledPaymentResponse plan(@AuthenticationPrincipal Jwt login, @Valid @RequestBody PlanRequest request) {
        long to = wallets.findIdByUserEmail(AuthService.normalize(request.toEmail())).orElseThrow(
                () -> ApiException.notFound("RECIPIENT_NOT_FOUND", "Nobody has an account with this email."));
        return service.plan(walletOf(login), to, request.amount(), request.note(), request.repeats(), request.firstOn());
    }

    @PostMapping("/scheduled-payments/{id}/stop")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Stop a planned payment", description = "Repeating it is safe.")
    void stop(@AuthenticationPrincipal Jwt login, @PathVariable long id) {
        service.stop(id, walletOf(login));
    }

    private long walletOf(Jwt login) {
        return TransferController.walletOf(login, wallets);
    }
}
