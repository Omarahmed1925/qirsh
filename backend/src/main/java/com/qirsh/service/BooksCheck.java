package com.qirsh.service;

import java.math.BigInteger;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Compares every stored balance with what the ledger says it should be. Only reads. */
@Component
public class BooksCheck {

    /**
     * One statement, so wallets and ledger are read from the same snapshot: a transfer that commits meanwhile is
     * seen whole or not at all. It takes no locks, so no payment waits for it.
     */
    private static final String COMPARE = """
            with books as (
                select w.id, w.balance as stored,
                       coalesce(sum(case e.direction when 'CREDIT' then e.amount else -e.amount end), 0) as ledger
                from wallets w left join ledger_entries e on e.wallet_id = w.id
                group by w.id
            ), totals as (
                select count(*) as wallets, count(*) filter (where stored <> ledger) as differing,
                       coalesce(sum(stored), 0) as balances
                from books
            ), listed as (
                select id, stored, ledger, stored - ledger as difference
                from books where stored <> ledger order by id limit :limit
            )
            select * from totals left join listed on true order by id
            """;

    static final int MAX_LISTED = 100;

    // The sums are BigInteger because a balance typed in by hand can be too large to add up in a long, and that
    // must be reported too.

    record Difference(long walletId, long stored, BigInteger ledger, BigInteger difference) {
    }

    /** {@code differing} counts every wallet that differs. {@code listed} holds the first {@link #MAX_LISTED}. */
    record Result(long wallets, long differing, BigInteger sum, List<Difference> listed) {

        boolean matches() {
            return differing == 0 && sum.signum() == 0;
        }
    }

    private final JdbcClient db;

    BooksCheck(JdbcClient db) {
        this.db = db;
    }

    Result run() {
        return db.sql(COMPARE).param("limit", MAX_LISTED).query(BooksCheck::read);
    }

    /** Every row repeats the totals. If no wallet differs, there is one row without a wallet. */
    private static Result read(ResultSet rows) throws SQLException {
        rows.next();
        long wallets = rows.getLong("wallets");
        long differing = rows.getLong("differing");
        BigInteger sum = whole(rows, "balances");
        List<Difference> listed = new ArrayList<>();
        if (differing > 0) {
            do {
                listed.add(new Difference(rows.getLong("id"), rows.getLong("stored"), whole(rows, "ledger"),
                        whole(rows, "difference")));
            } while (rows.next());
        }
        return new Result(wallets, differing, sum, listed);
    }

    /** PostgreSQL's sum of BIGINTs is a NUMERIC without decimals. */
    private static BigInteger whole(ResultSet row, String column) throws SQLException {
        return new BigInteger(row.getString(column));
    }
}
