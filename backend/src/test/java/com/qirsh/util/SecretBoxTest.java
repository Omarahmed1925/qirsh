package com.qirsh.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class SecretBoxTest {

    private final SecretBox box = new SecretBox(new byte[SecretBox.KEY_BYTES]);
    private final byte[] secret = { 1, 2, 3, 4, 5 };

    @Test
    void opensWhatItClosedAndNeverWritesItTheSameWayTwice() {
        assertThat(box.open(box.close(secret, 7), 7)).isEqualTo(secret);
        assertThat(box.close(secret, 7)).isNotEqualTo(box.close(secret, 7));
    }

    @Test
    void refusesAnotherOwnerAnotherKeyAndChangedBytes() {
        byte[] closed = box.close(secret, 7);
        byte[] otherKey = new byte[SecretBox.KEY_BYTES];
        otherKey[0] = 1;
        assertThatThrownBy(() -> box.open(closed, 8)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new SecretBox(otherKey).open(closed, 7)).isInstanceOf(IllegalStateException.class);
        closed[closed.length - 1] ^= 1;
        assertThatThrownBy(() -> box.open(closed, 7)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void isNotUsableWithoutAKey() {
        assertThat(new SecretBox(null).isUsable()).isFalse();
    }
}
