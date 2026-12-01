package io.deltastream.engine;

import io.deltastream.engine.util.Fixed;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.SplittableRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FixedTest {

    @Test
    void mulDivRoundsHalfAwayFromZero() {
        assertThat(Fixed.mulDiv(5, 1, 2)).isEqualTo(3);
        assertThat(Fixed.mulDiv(-5, 1, 2)).isEqualTo(-3);
        assertThat(Fixed.mulDiv(4, 1, 3)).isEqualTo(1);
        assertThat(Fixed.mulDiv(-4, 1, 3)).isEqualTo(-1);
        assertThat(Fixed.mulDiv(10, 7, 10)).isEqualTo(7);
    }

    @Test
    void mulDivMatchesBigIntegerWithoutOverflowForLargeNotionals() {
        SplittableRandom r = new SplittableRandom(7);
        for (int i = 0; i < 200_000; i++) {
            // notionals up to +/- 9e15 money units (9bn currency units at 1e6 scale), rates up to 100%
            long a = r.nextLong(-9_000_000_000_000_000L, 9_000_000_000_000_000L);
            long b = r.nextLong(-Fixed.RATE_SCALE, Fixed.RATE_SCALE);
            long expected = new BigDecimal(BigInteger.valueOf(a).multiply(BigInteger.valueOf(b)))
                    .divide(BigDecimal.valueOf(Fixed.RATE_SCALE), 0, RoundingMode.HALF_UP).longValueExact();
            assertThat(Fixed.mulDiv(a, b, Fixed.RATE_SCALE)).as("a=%d b=%d", a, b).isEqualTo(expected);
        }
    }

    @Test
    void mulDivFailsLoudlyInsteadOfWrapping() {
        assertThatThrownBy(() -> Fixed.mulDiv(Long.MAX_VALUE, Long.MAX_VALUE, 1))
                .isInstanceOf(ArithmeticException.class);
    }

    @Test
    void financingFollowsAct360AndClientSignConvention() {
        // client long $1,000,000 notional at 5.50% for 30 days pays 1,000,000 * 0.055 * 30/360 = 4,583.333333
        long amount = Fixed.financing(Fixed.money(1_000_000), Fixed.ratePct(5.5), 30);
        assertThat(amount).isEqualTo(-4_583_333_333L);
        // client short receives
        assertThat(Fixed.financing(Fixed.money(-1_000_000), Fixed.ratePct(5.5), 30)).isEqualTo(4_583_333_333L);
    }

    @Test
    void parseAndScaleHelpers() {
        assertThat(Fixed.parse("101.25", Fixed.PRICE_SCALE)).isEqualTo(101_250_000L);
        assertThat(Fixed.bps(50)).isEqualTo(500_000L);
        assertThat(Fixed.ratePct(5.33)).isEqualTo(5_330_000L);
    }
}
