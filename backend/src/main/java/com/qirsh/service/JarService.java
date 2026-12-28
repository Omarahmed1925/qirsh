package com.qirsh.service;

import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.qirsh.dto.JarResponse;
import com.qirsh.exception.ApiException;
import com.qirsh.model.Jar;
import com.qirsh.model.Transfer;
import com.qirsh.model.Wallet;
import com.qirsh.repository.JarRepository;
import com.qirsh.repository.WalletRepository;

/**
 * Savings jars: money a person puts aside. It leaves the balance, so it can't be spent by mistake, and only the owner can
 * take it out again. Money still moves only in {@link TransferService}.
 */
@Service
public class JarService {

    static final int MOST_JARS = 10;

    private final TransferService service;
    private final JarRepository jars;
    private final WalletRepository wallets;

    JarService(TransferService service, JarRepository jars, WalletRepository wallets) {
        this.service = service;
        this.jars = jars;
        this.wallets = wallets;
    }

    public List<JarResponse> list(long ownerId) {
        return jars.findOpen(ownerId);
    }

    @Transactional
    public JarResponse create(long ownerId, String name, Long goal) {
        // Of two jars made at once, the second waits here and then sees the first.
        if (!lock(ownerId).isActive()) {
            throw frozen();
        }
        if (jars.existsOpen(ownerId, name)) {
            throw ApiException.conflict("JAR_EXISTS", "You already have a jar with this name.");
        }
        if (jars.countOpen(ownerId) >= MOST_JARS) {
            throw ApiException.unprocessable("TOO_MANY_JARS",
                    "You can have " + MOST_JARS + " jars at most. Empty one and close it first.");
        }
        Wallet wallet = wallets.save(Wallet.forJar());
        Jar jar = jars.save(new Jar(wallet.getId(), ownerId, name, goal));
        return new JarResponse(jar.getId(), name, 0, goal, jar.getCreatedAt());
    }

    /** Null for none. */
    @Transactional
    public void setGoal(long jarId, long ownerId, Long goal) {
        lockBoth(jarId, ownerId);
        requireOpen(jarId);
        jars.findById(jarId).orElseThrow().setGoal(goal);
    }

    @Transactional
    public Transfer putIn(long jarId, long ownerId, long amount, UUID idempotencyKey) {
        lockBoth(jarId, ownerId);
        requireOpen(jarId);
        return service.transfer(ownerId, jarId, amount, idempotencyKey);
    }

    @Transactional
    public Transfer takeOut(long jarId, long ownerId, long amount, UUID idempotencyKey) {
        lockBoth(jarId, ownerId);
        requireOpen(jarId);
        return giveBack(jarId, ownerId, amount, idempotencyKey);
    }

    /** What is left goes back to the wallet. Closing twice is fine: the answer to the first may have been lost. */
    @Transactional
    public void close(long jarId, long ownerId) {
        long left = lockBoth(jarId, ownerId).getBalance();
        if (!jars.isOpen(jarId)) {
            return;
        }
        if (left > 0) {
            giveBack(jarId, ownerId, left, UUID.randomUUID());
        }
        jars.findById(jarId).orElseThrow().close();
    }

    /** The transfer's own messages speak about two people. */
    private Transfer giveBack(long jarId, long ownerId, long amount, UUID idempotencyKey) {
        try {
            return service.transfer(jarId, ownerId, amount, idempotencyKey);
        } catch (ApiException e) {
            throw switch (e.getCode()) {
                case "RECIPIENT_UNAVAILABLE" -> frozen();
                case "INSUFFICIENT_BALANCE" -> ApiException.unprocessable("NOT_ENOUGH_IN_JAR", "There isn't that much in this jar.");
                default -> e;
            };
        }
    }

    /** Locks as transfer() does, lower id first, so a jar can't be closed while money goes in. Returns the jar's wallet. */
    private Wallet lockBoth(long jarId, long ownerId) {
        // Someone else's jar looks like none, so nobody can find out which numbers exist.
        if (!jars.isOwnedBy(jarId, ownerId)) {
            throw notFound();
        }
        Wallet lower = lock(Math.min(jarId, ownerId));
        Wallet higher = lock(Math.max(jarId, ownerId));
        return lower.getId() == jarId ? lower : higher;
    }

    private void requireOpen(long jarId) {
        if (!jars.isOpen(jarId)) {
            throw notFound();
        }
    }

    private Wallet lock(long walletId) {
        return wallets.findByIdForUpdate(walletId).orElseThrow(JarService::notFound);
    }

    private static ApiException frozen() {
        return ApiException.unprocessable("WALLET_FROZEN", "Your wallet is frozen, so no money can go in or out.");
    }

    private static ApiException notFound() {
        return ApiException.notFound("JAR_NOT_FOUND", "This jar doesn't exist any more.");
    }
}
