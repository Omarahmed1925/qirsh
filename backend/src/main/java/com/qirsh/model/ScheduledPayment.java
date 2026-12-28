package com.qirsh.model;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** A payment planned ahead. The wallets are plain ids, so loading this never loads a wallet before it is locked. */
@Entity
@Table(name = "scheduled_payments")
public class ScheduledPayment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "from_wallet_id", updatable = false)
    private long fromWalletId;

    @Column(name = "to_wallet_id", updatable = false)
    private long toWalletId;

    @Column(updatable = false)
    private long amount;

    /** What the sender wrote, or null. */
    @Column(updatable = false)
    private String note;

    @Enumerated(EnumType.STRING)
    @Column(updatable = false)
    private Repeats repeats;

    @Column(name = "starts_on", updatable = false)
    private LocalDate startsOn;

    /** Null once it has ended or was stopped. */
    @Column(name = "next_on")
    private LocalDate nextOn;

    @Column(name = "last_missed_on")
    private LocalDate lastMissedOn;

    @Column(name = "created_at", updatable = false)
    private Instant createdAt = Instant.now();

    protected ScheduledPayment() {
    }

    public ScheduledPayment(long fromWalletId, long toWalletId, long amount, String note, Repeats repeats, LocalDate startsOn) {
        this.fromWalletId = fromWalletId;
        this.toWalletId = toWalletId;
        this.amount = amount;
        this.note = note;
        this.repeats = repeats;
        this.startsOn = startsOn;
        this.nextOn = startsOn;
    }

    public boolean isDue(LocalDate today) {
        return nextOn != null && !nextOn.isAfter(today);
    }

    /** Goes on to its first day after today. Days that passed while the API was down are left out, not paid all at once. */
    public void moveOn(LocalDate today) {
        nextOn = switch (repeats) {
            case ONCE -> null;
            case WEEKLY -> startsOn.plusWeeks(ChronoUnit.WEEKS.between(startsOn, today) + 1);
            case MONTHLY -> {
                long months = ChronoUnit.MONTHS.between(startsOn, today);
                // From the first day each time: the 31st becomes the 28th in February, and the 31st again in March.
                while (!startsOn.plusMonths(months).isAfter(today)) {
                    months++;
                }
                yield startsOn.plusMonths(months);
            }
        };
    }

    public void missed() {
        lastMissedOn = nextOn;
    }

    public void stop() {
        nextOn = null;
    }

    public Long getId() {
        return id;
    }

    public long getFromWalletId() {
        return fromWalletId;
    }

    public long getToWalletId() {
        return toWalletId;
    }

    public long getAmount() {
        return amount;
    }

    public String getNote() {
        return note;
    }

    public Repeats getRepeats() {
        return repeats;
    }

    public LocalDate getNextOn() {
        return nextOn;
    }

    public LocalDate getLastMissedOn() {
        return lastMissedOn;
    }
}
