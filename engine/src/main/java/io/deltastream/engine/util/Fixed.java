package io.deltastream.engine.util;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Allocation-free fixed-point arithmetic used on the hot path.
 *
 * <ul>
 *   <li>Prices and per-share amounts: micro-units ({@link #PRICE_SCALE} = 1e6).</li>
 *   <li>Money (cash flows, notionals, P&amp;L): micro-units of currency ({@link #MONEY_SCALE} = 1e6).</li>
 *   <li>Rates (benchmark, spread, pass-through): 1e-8 units ({@link #RATE_SCALE} = 1e8, so 5.33% = 5_330_000).</li>
 * </ul>
 *
 * Because prices and money share a scale, {@code qty * price} is already money and needs no rescaling.
 */
public final class Fixed {
    public static final long PRICE_SCALE = 1_000_000L;
    public static final long MONEY_SCALE = 1_000_000L;
    public static final long RATE_SCALE = 100_000_000L;
    /** ACT/360 day-count denominator. */
    public static final long DAY_COUNT_BASIS = 360L;

    private Fixed() {
    }

    /**
     * Computes {@code round(a * b / c)} (half away from zero) without intermediate overflow, provided
     * {@code |b| * c} fits in a long. Splits {@code a = q*c + r} so {@code a*b/c = q*b + r*b/c}, where
     * {@code |r*b| < |c*b|}. Allocation-free; throws {@link ArithmeticException} instead of silently wrapping.
     */
    public static long mulDiv(long a, long b, long c) {
        if (c <= 0) {
            throw new ArithmeticException("divisor must be positive: " + c);
        }
        long q = a / c;
        long r = a % c;
        long whole = Math.multiplyExact(q, b);
        long rb = Math.multiplyExact(r, b);
        long frac = rb / c;
        long rem = rb % c;
        // round half away from zero
        if (Math.abs(rem) * 2 >= c) {
            frac += (rb < 0) ? -1 : 1;
        }
        return Math.addExact(whole, frac);
    }

    /**
     * Financing accrual for one accrual period, from the client's point of view.
     *
     * @param signedNotional money at the last reset, positive for a client long
     * @param annualRate     effective annual rate (benchmark +/- spread), {@link #RATE_SCALE}
     * @param days           calendar days in the period (ACT/360)
     * @return cash flow to the client (negative = client pays)
     */
    public static long financing(long signedNotional, long annualRate, int days) {
        long perYear = mulDiv(signedNotional, annualRate, RATE_SCALE);
        return -mulDiv(perYear, days, DAY_COUNT_BASIS);
    }

    /** {@code value * ratio} where ratio is in {@link #RATE_SCALE}. */
    public static long applyRatio(long value, long ratio) {
        return mulDiv(value, ratio, RATE_SCALE);
    }

    /** Parses a decimal string such as "101.25" into a scaled long. Not for the hot path. */
    public static long parse(String decimal, long scale) {
        return new BigDecimal(decimal).multiply(BigDecimal.valueOf(scale))
                .setScale(0, RoundingMode.HALF_UP).longValueExact();
    }

    public static long price(double p) {
        return Math.round(p * PRICE_SCALE);
    }

    public static long money(double m) {
        return Math.round(m * MONEY_SCALE);
    }

    /** Percent to rate units: {@code rate(5.33)} = 5.33%. */
    public static long ratePct(double pct) {
        return Math.round(pct / 100.0 * RATE_SCALE);
    }

    /** Basis points to rate units: {@code bps(50)} = 0.50%. */
    public static long bps(double bps) {
        return Math.round(bps / 10_000.0 * RATE_SCALE);
    }

    public static double toDouble(long value, long scale) {
        return (double) value / scale;
    }

    public static BigDecimal toDecimal(long value, long scale) {
        return BigDecimal.valueOf(value).divide(BigDecimal.valueOf(scale));
    }
}
