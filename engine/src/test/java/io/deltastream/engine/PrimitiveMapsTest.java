package io.deltastream.engine;

import io.deltastream.engine.util.LongIntHashMap;
import io.deltastream.engine.util.LongObjectHashMap;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class PrimitiveMapsTest {

    @Test
    void longObjectMapAgreesWithHashMapUnderRandomOperations() {
        LongObjectHashMap<String> map = new LongObjectHashMap<>(4);
        Map<Long, String> ref = new HashMap<>();
        SplittableRandom r = new SplittableRandom(1);
        for (int i = 0; i < 300_000; i++) {
            long k = r.nextLong(-50_000, 50_000);
            if (r.nextBoolean()) {
                String v = "v" + i;
                assertThat(map.put(k, v)).isEqualTo(ref.put(k, v));
            } else {
                assertThat(map.get(k)).isEqualTo(ref.get(k));
            }
        }
        assertThat(map.size()).isEqualTo(ref.size());
        AtomicInteger seen = new AtomicInteger();
        map.forEachValue(v -> seen.incrementAndGet());
        assertThat(seen.get()).isEqualTo(ref.size());
    }

    @Test
    void longIntMapReturnsMissingValueAndGrows() {
        LongIntHashMap map = new LongIntHashMap(2, -1);
        for (int i = 0; i < 100_000; i++) {
            map.put(i * 31L + 7, i);
        }
        for (int i = 0; i < 100_000; i++) {
            assertThat(map.get(i * 31L + 7)).isEqualTo(i);
        }
        assertThat(map.get(-5)).isEqualTo(-1);
        assertThat(map.size()).isEqualTo(100_000);
    }
}
