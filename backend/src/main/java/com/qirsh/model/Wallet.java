package com.qirsh.model;


import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;

@Entity
@Table(name = "wallets")
public class Wallet {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Null for the system wallet and for a savings jar. */
    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id")
    private User user;

    @Enumerated(EnumType.STRING)
    private WalletType type = WalletType.USER;

    private String currency = "EGP";

    /** Whole piasters. */
    private long balance;

    @Enumerated(EnumType.STRING)
    private WalletStatus status = WalletStatus.ACTIVE;

    protected Wallet() {
    }

    public Wallet(User user) {
        this.user = user;
    }

    /** An empty savings jar. {@link Jar} says whose it is. */
    public static Wallet forJar() {
        Wallet wallet = new Wallet();
        wallet.type = WalletType.JAR;
        return wallet;
    }

    public boolean canPay(long amount) {
        return type == WalletType.SYSTEM || balance >= amount;
    }

    // addExact and subtractExact throw on overflow, where + and - would silently wrap around.

    public void credit(long amount) {
        balance = Math.addExact(balance, amount);
    }

    public void debit(long amount) {
        balance = Math.subtractExact(balance, amount);
    }

    /** Only for a wallet that is locked. Otherwise a payment under way could miss it. */
    public void changeStatus(WalletStatus status) {
        this.status = status;
    }

    public Long getId() {
        return id;
    }

    public User getUser() {
        return user;
    }

    public WalletType getType() {
        return type;
    }

    public String getCurrency() {
        return currency;
    }

    public long getBalance() {
        return balance;
    }

    public WalletStatus getStatus() {
        return status;
    }

    public boolean isActive() {
        return status == WalletStatus.ACTIVE;
    }
}
