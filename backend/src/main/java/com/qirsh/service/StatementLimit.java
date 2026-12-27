package com.qirsh.service;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.qirsh.exception.ApiException;

/**
 * How many statements are made at once. Each is in memory as a whole, so without a limit one person could use up the
 * memory of the whole API, and then nobody could pay. It counts for this copy of the API, because so does the memory.
 */
@Component
public class StatementLimit {

    /** This many of the largest files fit in 512 MB of memory, with most of it to spare for everything else. */
    static final int AT_ONCE = 3;
    private static final long WAIT_SECONDS = 2;
    /** Counts those who wait and those whose file is still being sent: someone can read theirs very slowly. */
    static final int MOST_TURNS = 20;

    /** Fair, so whoever waits the longest is next. */
    private final Semaphore places = new Semaphore(AT_ONCE, true);
    private final Set<Long> busyWallets = new HashSet<>();

    /** One wallet's turn. Closing it lets that wallet have its next statement. */
    public interface Turn extends AutoCloseable {
        @Override
        void close();
    }

    /** Refuses at once if this wallet has a statement that isn't sent yet, so nobody can take every place. */
    public synchronized Turn turnOf(long walletId) {
        if (busyWallets.contains(walletId)) {
            throw ApiException.tooManyRequests("STATEMENT_IN_PROGRESS",
                    "Another statement of yours is still being prepared. Try again in a moment.", 1);
        }
        if (busyWallets.size() >= MOST_TURNS) {
            throw busy();
        }
        busyWallets.add(walletId);
        return () -> end(walletId);
    }

    private synchronized void end(long walletId) {
        busyWallets.remove(walletId);
    }

    /**
     * Makes a file in one of the places, and waits a moment if all are taken. Reading the rows belongs inside
     * {@code maker}. A database connection doesn't belong around this, or those who wait would hold one.
     */
    public byte[] make(Supplier<byte[]> maker) {
        if (!aPlaceIsFree()) {
            throw busy();
        }
        try {
            return maker.get();
        } finally {
            places.release();
        }
    }

    private static ApiException busy() {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "STATEMENTS_BUSY",
                "Too many statements are being prepared right now. Try again in a moment.");
    }

    private boolean aPlaceIsFree() {
        try {
            return places.tryAcquire(WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
