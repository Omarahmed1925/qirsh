package com.qirsh.service;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Stream;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.qirsh.dto.AdminTransferResponse;
import com.qirsh.exception.ApiException;
import com.qirsh.model.NotificationKind;
import com.qirsh.model.Transfer;
import com.qirsh.model.User;
import com.qirsh.model.Wallet;
import com.qirsh.repository.JarRepository;
import com.qirsh.repository.TransferRepository;
import com.qirsh.repository.UserRepository;
import com.qirsh.repository.WalletRepository;
import com.qirsh.util.Money;

/** Undoes a transfer by making a new one the other way, so the history stays as it was. */
@Service
public class ReversalService {

    /** After this, people count on the money being theirs. An older mistake needs a new payment. */
    private static final Duration CAN_BE_REVERSED_FOR = Duration.ofDays(30);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH)
            .withZone(ZoneId.of("Africa/Cairo"));

    private final TransferService service;
    private final TransferRepository transfers;
    private final WalletRepository wallets;
    private final JarRepository jars;
    private final UserRepository users;
    private final Notices notices;
    private final NotificationService notifications;

    ReversalService(TransferService service, TransferRepository transfers, WalletRepository wallets,
            JarRepository jars, UserRepository users, Notices notices, NotificationService notifications) {
        this.service = service;
        this.transfers = transfers;
        this.wallets = wallets;
        this.jars = jars;
        this.users = users;
        this.notices = notices;
        this.notifications = notifications;
    }

    /** Moves the full amount back. It is one transaction: the money moves, the link and the reason are stored and both people get an email, or none of these. */
    @Transactional
    public AdminTransferResponse reverse(long transferId, String reason, long adminId) {
        // Of two reversals of one transfer, the second waits here and then finds the first. Payments never lock a
        // transfer, and every reversal locks its transfer before any wallet, so this can't cause a deadlock.
        Transfer first = transfers.findByIdForUpdate(transferId).orElseThrow(
                () -> ApiException.notFound("TRANSFER_NOT_FOUND", "This transfer doesn't exist."));
        if (first.getReversesTransferId() != null) {
            throw ApiException.unprocessable("IS_A_REVERSAL", "This is a reversal, so it can't be reversed.");
        }
        if (transfers.existsByReversesTransferId(transferId)) {
            throw ApiException.conflict("ALREADY_REVERSED",
                    "This transfer was already reversed, so nothing more was moved.");
        }
        if (first.getCreatedAt().isBefore(Instant.now().minus(CAN_BE_REVERSED_FOR))) {
            throw ApiException.unprocessable("TOO_OLD", "This transfer is more than " + CAN_BE_REVERSED_FOR.toDays()
                    + " days old, so it can't be reversed any more.");
        }
        // Only ids: getId on a wallet that isn't loaded doesn't load it. Anything else would read the balance before
        // the wallet is locked.
        long sender = first.getFrom().getId();
        long receiver = first.getTo().getId();
        if (wallets.isOneAJar(sender, receiver)) {
            throw ApiException.unprocessable("OWN_JAR",
                    "This person moved money to or from their own savings jar, so there's nothing to reverse.");
        }
        long own = wallets.findIdByUserId(adminId).orElse(-1L);
        if (own == sender || own == receiver) {
            throw ApiException.unprocessable("OWN_TRANSFER", "You can't reverse your own transfer. Ask another admin.");
        }

        Transfer reversal;
        try {
            takeFromJars(receiver, sender, first.getAmount());
            // A random key: with one that can be guessed, a user could take it first and block the reversal.
            // It ignores a freeze. Otherwise an admin would have to unfreeze a thief's wallet first, and the thief
            // could spend the money before it goes back.
            reversal = service.transfer(receiver, sender, first.getAmount(), UUID.randomUUID(), null, true);
        } catch (ApiException e) {
            throw forAdmin(e, first);
        }
        User admin = users.findById(adminId).orElseThrow();
        reversal.markAsReversalOf(first, admin, reason);
        tellBoth(first, reason);
        boolean fromSomeone = first.getFrom().getUser() != null;
        notifications.add(receiver, NotificationKind.TAKEN_BACK, fromSomeone ? sender : null, first.getAmount());
        if (fromSomeone) {
            notifications.add(sender, NotificationKind.CAME_BACK, receiver, first.getAmount());
        }
        return new AdminTransferResponse(reversal.getId(), emailOf(first.getTo().getUser()),
                emailOf(first.getFrom().getUser()), reversal.getAmount(), reversal.getCreatedAt(),
                transferId, admin.getEmail(), reason, null, false);
    }

    /**
     * If the wallet has too little, the rest comes out of the person's savings jars. Otherwise a thief could put the money
     * in one, and it could never go back. If all of it together is too little, the whole reversal fails and nothing moves.
     */
    private void takeFromJars(long receiver, long sender, long amount) {
        // All locks in one order, lower id first, as everywhere.
        List<Long> jarIds = jars.findOpenIds(receiver);
        Map<Long, Wallet> locked = new TreeMap<>();
        Stream.concat(Stream.of(receiver, sender), jarIds.stream()).sorted()
                .forEach(id -> locked.put(id, wallets.findByIdForUpdate(id).orElseThrow()));
        long missing = locked.get(receiver).canPay(amount) ? 0 : amount - locked.get(receiver).getBalance();
        for (long jarId : jarIds) {
            long taken = Math.min(missing, locked.get(jarId).getBalance());
            if (taken > 0) {
                service.transfer(jarId, receiver, taken, UUID.randomUUID(), null, true);
                missing -= taken;
            }
        }
    }

    /** Only the person who loses the money hears why. Nobody hears which admin it was. */
    private void tellBoth(Transfer first, String reason) {
        String amount = Money.format(first.getAmount()) + " EGP";
        String day = DAY.format(first.getCreatedAt());
        String sender = emailOf(first.getFrom().getUser());
        String receiver = emailOf(first.getTo().getUser());
        notices.add(receiver, sender == null ? "Money you added was taken back" : "A payment to you was reversed", """
                %s on %s. We took this money back out of your wallet%s.

                The reason: %s
                """.formatted(sender == null ? "You added " + amount : sender + " sent you " + amount, day,
                sender == null ? "" : " and returned it", reason));
        if (sender != null) {
            notices.add(sender, "Your payment came back", """
                    You sent %s to %s on %s. We reversed this payment, so the money is in your wallet again.
                    """.formatted(amount, receiver, day));
        }
    }

    /** The transfer's own messages speak to the person who sends the money, which isn't the admin. */
    private static ApiException forAdmin(ApiException refusal, Transfer first) {
        String message = switch (refusal.getCode()) {
            // Only a person can run out: the system wallet pays any amount.
            case "INSUFFICIENT_BALANCE" -> first.getTo().getUser().getEmail()
                    + " doesn't have enough money left, so nothing was moved.";
            default -> refusal.getMessage();
        };
        return new ApiException(refusal.getStatus(), refusal.getCode(), message);
    }

    /** Null for the system wallet, which has no user. */
    private static String emailOf(User user) {
        return user == null ? null : user.getEmail();
    }
}
