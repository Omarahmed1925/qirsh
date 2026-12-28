package com.qirsh.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import com.qirsh.exception.ApiException;

/** The limit alone, with a clock that the test moves. */
@ExtendWith(OutputCaptureExtension.class)
class EmailLimitTest {

    private static final String IP = "203.0.113.9";

    private Instant now = Instant.parse("2026-01-01T10:00:00Z");
    private final EmailLimit limit = new EmailLimit(2, 1000, () -> now);

    @Test
    void anAddressCountsForAnHourAfterItWasLastAskedFor() {
        limit.count(IP, "one@test.example");
        now = now.plus(Duration.ofMinutes(30));
        limit.count(IP, "two@test.example");
        now = now.plus(Duration.ofMinutes(20));
        limit.count(IP, "one@test.example");

        now = now.plus(Duration.ofMinutes(39));   // 59 minutes after "two", 89 after the first "one"
        assertRefused(IP, "three@test.example");
        now = now.plus(Duration.ofMinutes(1));
        limit.count(IP, "three@test.example");    // instead of "two"
        assertRefused(IP, "four@test.example");
        limit.count(IP, "one@test.example");
    }

    @Test
    void saysHowLongUntilThereIsRoomAgain() {
        limit.count(IP, "one@test.example");
        now = now.plus(Duration.ofMinutes(20));
        limit.count(IP, "two@test.example");
        now = now.plus(Duration.ofMillis(500));
        long wait = Duration.ofMinutes(40).toSeconds();   // 39 minutes and 59.5 seconds, rounded up
        assertThatThrownBy(() -> limit.count(IP, "three@test.example")).isInstanceOfSatisfying(ApiException.class,
                e -> assertThat(e.getRetryAfterSeconds()).isEqualTo(wait));

        now = now.plusSeconds(wait);
        limit.count(IP, "three@test.example");
    }

    @Test
    void forgetsPlacesAfterAnHour() {
        for (int i = 0; i < 100; i++) {
            limit.count("198.51.100." + i, "one@test.example");
        }
        now = now.plus(Duration.ofMinutes(59));
        limit.count("198.51.100.0", "two@test.example");
        assertThat(limit.places()).isEqualTo(100);

        now = now.plus(Duration.ofMinutes(1));
        limit.count(IP, "one@test.example");
        assertThat(limit.places()).isEqualTo(2);   // this one, and the one that asked again

        now = now.plus(Duration.ofHours(1));
        limit.count(IP, "two@test.example");
        limit.count(IP, "three@test.example");
        assertThat(limit.places()).isEqualTo(1);
    }

    @Test
    void letterCaseAndSpacesDontMakeAnotherAddress() {
        limit.count(IP, "omar@test.example");
        limit.count(IP, "Omar@Test.Example");
        limit.count(IP, "  omar@test.example ");
        limit.count(IP, "two@test.example");
        assertRefused(IP, "three@test.example");
    }

    @ParameterizedTest
    @CsvSource({
            "2001:db8:1:2::1, 2001:db8:1:2:ffff:ffff:ffff:ffff, true",
            "2001:db8:1:2::1, 2001:0DB8:0001:0002:0:0:0:9, true",
            "2001:db8:1:2::1, 2001:db8:1:3::1, false",
            "fe80::1%eth0, fe80::2%12, true",
            "203.0.113.7, ::ffff:203.0.113.7, true",        // one IPv4 address, written in two ways
            "::ffff:203.0.113.7, ::ffff:203.0.113.8, false",
            "203.0.113.7, 203.0.113.8, false" })
    void aPlaceIsAnIpv4AddressOrTheFirst64BitsOfAnIpv6One(String one, String other, boolean same) {
        limit.count(one, "one@test.example");
        limit.count(one, "two@test.example");
        if (same) {
            assertRefused(other, "three@test.example");
        } else {
            assertThatCode(() -> limit.count(other, "three@test.example")).doesNotThrowAnyException();
        }
    }

    /** A proxy could pass on something else than an IP address. That must not make a new place each time. */
    @Test
    void whatIsntAnIpAddressIsAllOnePlace() {
        limit.count("203.0.113.7:50001", "one@test.example");
        limit.count("unknown", "two@test.example");
        for (String ip : new String[] { null, "", "::zz", "zz::1", "ab.cd", "[2001:db8::1]:443" }) {
            assertRefused(ip, "three@test.example");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "127.0.0.1", "10.1.2.3", "172.18.0.1", "192.168.1.5", "100.64.0.1", "::1", "fd00::1",
            "not an ip" })
    @NullSource
    void saysToCheckTheProxyIfThePlaceIsPrivate(String ip, CapturedOutput output) {
        reachLimit(ip);
        assertThat(output.getAll()).containsOnlyOnce("WARN").contains("X-Forwarded-For").doesNotContain("test.example");
        if (ip != null) {
            assertThat(output.getAll()).doesNotContain(ip);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { IP, "172.32.0.1", "2001:db8:1:2::1" })
    void doesntMentionTheProxyIfThePlaceIsPublic(String ip, CapturedOutput output) {
        reachLimit(ip);
        assertThat(output.getAll()).containsOnlyOnce("WARN")
                .doesNotContain("X-Forwarded-For").doesNotContain("test.example").doesNotContain(ip);
    }

    /** One warning each time a place reaches the limit, or whoever keeps asking could fill the log. */
    @Test
    void warnsAgainOnlyWhenThePlaceReachesTheLimitAgain(CapturedOutput output) {
        reachLimit(IP);
        assertThat(output.getAll()).containsOnlyOnce("WARN");
        now = now.plus(Duration.ofHours(1));
        reachLimit(IP);
        assertThat(output.getAll().split("WARN", -1)).hasSize(3);
    }

    /** Someone with a whole IPv6 block has 65,536 places. Together they get as much as five. */
    @Test
    void aBlockOfIpv6NetworksHasALimitOfItsOwn() {
        for (int i = 0; i < 10; i++) {
            limit.count("2001:db8:1:" + i + "::1", i + "@test.example");
        }
        assertRefused("2001:db8:1:ffff::1", "new@test.example");
        limit.count("2001:db8:1:ffff::1", "3@test.example");   // already counts
        limit.count("2001:db8:2::1", "new@test.example");      // another block
        now = now.plus(Duration.ofHours(1));
        limit.count("2001:db8:1:ffff::1", "new@test.example");
    }

    /** Never nothing: then someone with many networks could keep everyone else out. */
    @Test
    void whenFarMoreThanNormalAreAskedForEveryPlaceGetsLess(CapturedOutput output) {
        var busy = new EmailLimit(8, 10, () -> now);
        String early = "192.0.2.77";
        for (int i = 0; i < 5; i++) {
            busy.count(early, i + "@test.example");
        }
        now = now.plusSeconds(60);
        for (int i = 5; i < 10; i++) {
            busy.count("198.51.100." + i, i + "@test.example");
        }
        assertThat(output.getAll()).doesNotContain("WARN");
        busy.count("198.51.100.10", "10@test.example");
        busy.count(IP, "one@test.example");
        busy.count(IP, "two@test.example");
        assertThatThrownBy(() -> busy.count(IP, "three@test.example")).isInstanceOf(ApiException.class);
        // Whatever a place asked for before, it still gets some.
        busy.count(early, "four@test.example");
        busy.count(early, "five@test.example");
        assertThatThrownBy(() -> busy.count(early, "six@test.example")).isInstanceOfSatisfying(ApiException.class,
                e -> assertThat(e.getRetryAfterSeconds()).isEqualTo(3600));
        assertThat(output.getAll()).contains("altogether").doesNotContain("test.example");
        now = now.plus(Duration.ofHours(1));
        for (int i = 0; i < 8; i++) {
            busy.count(IP, i + "@test.example");
        }
        assertThat(busy.places()).isEqualTo(1);
    }

    private void reachLimit(String ip) {
        limit.count(ip, "one@test.example");
        limit.count(ip, "two@test.example");
        for (int i = 0; i < 3; i++) {
            assertRefused(ip, "three@test.example");
        }
    }

    private void assertRefused(String ip, String email) {
        assertThatThrownBy(() -> limit.count(ip, email)).isInstanceOfSatisfying(ApiException.class, e -> {
            assertThat(e.getCode()).isEqualTo("TOO_MANY_ADDRESSES");
            assertThat(e.getStatus().value()).isEqualTo(429);
        });
    }
}
