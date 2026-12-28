package com.qirsh.service;

import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.qirsh.exception.ApiException;
import com.qirsh.model.LedgerEntry;
import com.qirsh.model.NotificationKind;
import com.qirsh.model.Transfer;
import com.qirsh.model.Wallet;
import com.qirsh.model.WalletType;
import com.qirsh.repository.LedgerEntryRepository;
import com.qirsh.repository.TransferRepository;
import com.qirsh.repository.WalletRepository;

/**
 * The only place in the application where money moves. Top-ups come through here too, with the
 * system wallet as the sender.
 */
@Service
public class TransferService {

    private final WalletRepository wallets;
    private final TransferRepository transfers;
    private final LedgerEntryRepository ledger;
    private final Outbox outbox;
    private final NotificationService notifications;

    TransferService(WalletRepository wallets, TransferRepository transfers, LedgerEntryRepository ledger,
            Outbox outbox, NotificationService notifications) {
        this.wallets = wallets;
        this.transfers = transfers;
        this.ledger = ledger;
        this.outbox = outbox;
        this.notifications = notifications;
    }

    /**
     * Moves {@code amount} piasters between two wallets. It is one transaction: either every line
     * below takes effect, or none does.
     */
    @Transactional
    public Transfer transfer(long fromId, long toId, long amount, UUID idempotencyKey) {
        return transfer(fromId, toId, amount, idempotencyKey, null, false);
    }

    /**
     * The same, with the sender's note, and {@code ignoreFreeze} lets the money leave or reach a frozen wallet. It is only for giving money
     * back, so it can't be called from outside this package.
     */
    @Transactional
    Transfer transfer(long fromId, long toId, long amount, UUID idempotencyKey, String note, boolean ignoreFreeze) {
        if (amount <= 0) {
            throw ApiException.badRequest("INVALID_AMOUNT", "The amount must be more than zero.");
        }
        if (fromId == toId) {
            throw ApiException.unprocessable("SAME_WALLET", "You can't send money to yourself.");
        }

        // 1. Lock both wallets, always the lower id first. If A→B and B→A run together, both ask for
        //    the same wallet first, so one waits for the other. In from/to order, each could hold one
        //    lock and wait forever for the other's: a deadlock.
        Wallet lower = lock(Math.min(fromId, toId));
        Wallet higher = lock(Math.max(fromId, toId));
        Wallet from = lower.getId() == fromId ? lower : higher;
        Wallet to = from == lower ? higher : lower;

        // 2. Seen this request before? Return the first result and move nothing. This comes after the
        //    locks, so of two copies arriving together the second waits here and then finds the first.
        var previous = transfers.findByIdempotencyKey(idempotencyKey);
        if (previous.isPresent()) {
            if (!previous.get().matches(from, to, amount)) {
                throw ApiException.idempotencyKeyReused();
            }
            return previous.get();
        }

        // 3. Check the rules. The balance can't change between this check and the update in step 5,
        //    because we hold the lock. Checking before locking is how wallets go below zero.
        requireAllowed(from, to, amount, ignoreFreeze);

        // 4. Write the history: one transfer, one debit and one credit of the same amount.
        Transfer transfer = transfers.save(new Transfer(from, to, amount, idempotencyKey, note));
        ledger.save(LedgerEntry.debit(transfer));
        ledger.save(LedgerEntry.credit(transfer));
        outbox.transferCompleted(transfer);
        // Not for money that is given back, which has words of its own, or that stays with the same person.
        if (!ignoreFreeze && from.getType() == WalletType.USER && to.getType() == WalletType.USER) {
            notifications.add(toId, NotificationKind.RECEIVED, fromId, amount);
        }

        // 5. Update the balances. Hibernate writes them at commit, and only then are the locks released.
        from.debit(amount);
        to.credit(amount);
        return transfer;
    }

    /** Both wallets must be locked. */
    static void requireAllowed(Wallet from, Wallet to, long amount, boolean ignoreFreeze) {
        if (!ignoreFreeze && !from.isActive()) {
            throw ApiException.unprocessable("WALLET_FROZEN", "Your wallet is frozen, so it can't send money.");
        }
        if (!ignoreFreeze && !to.isActive()) {
            throw ApiException.unprocessable("RECIPIENT_UNAVAILABLE", "This wallet can't receive money right now.");
        }
        if (!from.getCurrency().equals(to.getCurrency())) {
            throw ApiException.unprocessable("CURRENCY_MISMATCH", "Both wallets must use the same currency.");
        }
        if (!from.canPay(amount)) {
            throw ApiException.unprocessable("INSUFFICIENT_BALANCE", "Your balance is too low for this transfer.");
        }
    }

    private Wallet lock(long walletId) {
        return wallets.findByIdForUpdate(walletId)
                .orElseThrow(() -> ApiException.notFound("WALLET_NOT_FOUND", "This wallet doesn't exist."));
    }
}
