package com.qirsh.dto;

import java.time.Instant;

import com.qirsh.model.HeldStatus;
import com.qirsh.model.PaymentRequest;
import com.qirsh.model.RequestStatus;

import io.swagger.v3.oas.annotations.media.Schema;

/** A request as one of its two people sees it. */
public record PaymentRequestResponse(
        long id,
        @Schema(description = "The other person's email") String counterparty,
        @Schema(description = "Whole piasters, always positive", example = "5000") long amount,
        @Schema(description = "What the person who asks wrote. Null if nothing.", nullable = true) String note,
        String currency,
        @Schema(description = "CHECKING means that it was paid, and the payment waits for a check.") State status,
        Instant createdAt) {

    public enum State { PENDING, CHECKING, PAID, DECLINED, CANCELLED, EXPIRED }

    /** {@code held} is the state of its last payment that had to wait, or null. */
    public static PaymentRequestResponse of(PaymentRequest request, HeldStatus held, String counterparty, Instant expiredBefore) {
        State state = request.getStatus() != RequestStatus.PENDING ? State.valueOf(request.getStatus().name())
                : held == HeldStatus.HELD ? State.CHECKING
                : request.getCreatedAt().isBefore(expiredBefore) ? State.EXPIRED : State.PENDING;
        return new PaymentRequestResponse(request.getId(), counterparty, request.getAmount(), request.getNote(), "EGP",
                state, request.getCreatedAt());
    }
}
