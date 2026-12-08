package com.thirdprd.payment.ledger.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Single authoritative source of truth for FastPay platform fees and GST calculations.
 * Uses BigDecimal with HALF_UP rounding into minor units (paise); never floating-point.
 */
@Component
public class FeePolicy {

    public static final BigDecimal DEFAULT_FEE_RATE = new BigDecimal("0.018");
    public static final BigDecimal DEFAULT_GST_RATE = new BigDecimal("0.18");

    private final BigDecimal defaultFeeRate;
    private final BigDecimal gstRate;

    public FeePolicy() {
        this(DEFAULT_FEE_RATE, DEFAULT_GST_RATE);
    }

    public FeePolicy(
            @Value("${payment.fee.default-rate:0.018}") BigDecimal defaultFeeRate,
            @Value("${payment.fee.gst-rate:0.18}") BigDecimal gstRate) {
        this.defaultFeeRate = (defaultFeeRate != null && defaultFeeRate.compareTo(BigDecimal.ZERO) >= 0)
                ? defaultFeeRate : DEFAULT_FEE_RATE;
        this.gstRate = (gstRate != null && gstRate.compareTo(BigDecimal.ZERO) >= 0)
                ? gstRate : DEFAULT_GST_RATE;
    }

    public FeeBreakdown calculate(long grossPaise) {
        return calculate(grossPaise, null);
    }

    public FeeBreakdown calculate(long grossPaise, BigDecimal overrideFeeRate) {
        if (grossPaise <= 0) {
            throw new IllegalArgumentException("Gross amount in minor units must be strictly positive: " + grossPaise);
        }
        BigDecimal effectiveRate = (overrideFeeRate != null && overrideFeeRate.compareTo(BigDecimal.ZERO) >= 0)
                ? overrideFeeRate : defaultFeeRate;

        long feePaise = BigDecimal.valueOf(grossPaise)
                .multiply(effectiveRate)
                .setScale(0, RoundingMode.HALF_UP)
                .longValueExact();

        long gstPaise = BigDecimal.valueOf(feePaise)
                .multiply(gstRate)
                .setScale(0, RoundingMode.HALF_UP)
                .longValueExact();

        long totalDeductions = feePaise + gstPaise;
        if (totalDeductions > grossPaise) {
            throw new IllegalStateException("Calculated fees (" + totalDeductions + ") exceed gross amount (" + grossPaise + ")");
        }

        long netPaise = grossPaise - totalDeductions;
        return new FeeBreakdown(grossPaise, feePaise, gstPaise, netPaise);
    }

    public record FeeBreakdown(long grossPaise, long feePaise, long gstPaise, long netPaise) {
    }
}
