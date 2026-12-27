package com.qirsh.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.stream.LongStream;

import org.junit.jupiter.api.Test;

import com.qirsh.exception.ApiException;

/** The rest of the limit is tested through the API, in StatementTest. */
class StatementLimitTest {

    private final StatementLimit limit = new StatementLimit();

    /** Those who read slowly keep their files in memory, however many people do that. */
    @Test
    void onlySoManyStatementsAreWaitedForOrSentAtOnce() {
        var turns = LongStream.range(0, StatementLimit.MOST_TURNS).mapToObj(limit::turnOf).toList();
        assertThat(refusalOf(100)).isEqualTo("STATEMENTS_BUSY");
        assertThat(refusalOf(3)).isEqualTo("STATEMENT_IN_PROGRESS");

        turns.get(3).close();
        limit.turnOf(100).close();
        limit.turnOf(3).close();
    }

    private String refusalOf(long walletId) {
        return catchThrowableOfType(ApiException.class, () -> limit.turnOf(walletId)).getCode();
    }
}
