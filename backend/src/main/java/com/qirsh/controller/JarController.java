package com.qirsh.controller;

import java.util.List;
import java.util.UUID;

import org.hibernate.validator.constraints.CodePointLength;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.qirsh.dto.JarResponse;
import com.qirsh.dto.ReasonRequest;
import com.qirsh.repository.WalletRepository;
import com.qirsh.service.JarService;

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
@Tag(name = "Savings jars")
public class JarController {

    record NewJar(
            @Schema(example = "New laptop")
            @NotBlank(message = "Give the jar a name.")
            @Pattern(regexp = ReasonRequest.NO_CONTROL_CHARACTERS, message = "Use plain text, without tabs or line breaks.")
            @CodePointLength(max = 40, message = "Use at most 40 characters.") String name,
            @Schema(description = "What you want to save, in whole piasters. Optional", example = "500000")
            @Positive(message = "The amount must be more than zero.")
            @Max(value = TransferController.MAX_AMOUNT, message = "A goal can be at most 1,000,000 EGP.") Long goal) {

        NewJar {
            name = name == null ? null : name.strip();
        }
    }

    record Goal(
            @Schema(description = "Whole piasters. Null takes the goal away", example = "500000")
            @Positive(message = "The amount must be more than zero.")
            @Max(value = TransferController.MAX_AMOUNT, message = "A goal can be at most 1,000,000 EGP.") Long goal) {
    }

    record JarAmount(
            @Schema(description = "Whole piasters", example = "14000")
            @NotNull(message = "Enter an amount.")
            @Positive(message = "The amount must be more than zero.")
            @Max(value = TransferController.MAX_AMOUNT, message = "You can move at most 1,000,000 EGP at a time.") Long amount) {
    }

    /** {@code transferId} is the same when a request is repeated. */
    record JarMove(long transferId, List<JarResponse> jars) {
    }

    record JarList(List<JarResponse> items) {
    }

    private final JarService service;
    private final WalletRepository wallets;

    JarController(JarService service, WalletRepository wallets) {
        this.service = service;
        this.wallets = wallets;
    }

    @GetMapping("/jars")
    @Operation(summary = "Your savings jars, oldest first")
    JarList list(@AuthenticationPrincipal Jwt login) {
        return new JarList(service.list(walletOf(login)));
    }

    @PostMapping("/jars")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Start a savings jar", description = "At most 10, each with a name of its own.")
    JarResponse create(@AuthenticationPrincipal Jwt login, @Valid @RequestBody NewJar jar) {
        return service.create(walletOf(login), jar.name(), jar.goal());
    }

    @PutMapping("/jars/{id}/goal")
    @Operation(summary = "Set, change or take away what you want to save in a jar", description = "It moves no money.")
    JarList setGoal(@AuthenticationPrincipal Jwt login, @PathVariable long id, @Valid @RequestBody Goal request) {
        long wallet = walletOf(login);
        service.setGoal(id, wallet, request.goal());
        return new JarList(service.list(wallet));
    }

    @PostMapping("/jars/{id}/put-in")
    @Operation(summary = "Move money from your wallet to a jar",
            description = "Repeat a request with the same Idempotency-Key and the money still moves only once.")
    JarMove putIn(@AuthenticationPrincipal Jwt login, @PathVariable long id,
            @RequestHeader("Idempotency-Key") UUID idempotencyKey, @Valid @RequestBody JarAmount request) {
        long wallet = walletOf(login);
        return new JarMove(service.putIn(id, wallet, request.amount(), idempotencyKey).getId(), service.list(wallet));
    }

    @PostMapping("/jars/{id}/take-out")
    @Operation(summary = "Move money from a jar back to your wallet",
            description = "Repeat a request with the same Idempotency-Key and the money still moves only once.")
    JarMove takeOut(@AuthenticationPrincipal Jwt login, @PathVariable long id,
            @RequestHeader("Idempotency-Key") UUID idempotencyKey, @Valid @RequestBody JarAmount request) {
        long wallet = walletOf(login);
        return new JarMove(service.takeOut(id, wallet, request.amount(), idempotencyKey).getId(), service.list(wallet));
    }

    @PostMapping("/jars/{id}/close")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Close a jar", description = "What is left in it goes back to your wallet. Repeating it is safe.")
    void close(@AuthenticationPrincipal Jwt login, @PathVariable long id) {
        service.close(id, walletOf(login));
    }

    private long walletOf(Jwt login) {
        return TransferController.walletOf(login, wallets);
    }
}
