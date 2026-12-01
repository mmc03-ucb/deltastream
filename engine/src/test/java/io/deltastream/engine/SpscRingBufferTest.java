package io.deltastream.engine;

import io.deltastream.engine.core.SpscRingBuffer;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SpscRingBufferTest {

    @Test
    void deliversEveryEventExactlyOnceInOrderAcrossThreads() throws Exception {
        SpscRingBuffer ring = new SpscRingBuffer(1024);
        final long total = 5_000_000;
        long[] state = {0, 0}; // [nextExpected, errors]
        Thread consumer = new Thread(() -> {
            while (state[0] < total) {
                ring.drain(e -> {
                    if (e.seq != state[0]) {
                        state[1]++;
                    }
                    state[0]++;
                }, 256);
            }
        });
        consumer.start();
        for (long i = 0; i < total; i++) {
            long s = ring.claim();
            ring.slot(s).seq = i;
            ring.publish(s);
        }
        consumer.join(30_000);
        assertThat(state[0]).isEqualTo(total);
        assertThat(state[1]).isZero();
        assertThat(ring.isDrained()).isTrue();
    }

    @Test
    void drainRespectsBatchLimit() {
        SpscRingBuffer ring = new SpscRingBuffer(8);
        for (int i = 0; i < 5; i++) {
            ring.publish(ring.claim());
        }
        assertThat(ring.drain(e -> { }, 3)).isEqualTo(3);
        assertThat(ring.drain(e -> { }, 3)).isEqualTo(2);
        assertThat(ring.drain(e -> { }, 3)).isZero();
    }
}
