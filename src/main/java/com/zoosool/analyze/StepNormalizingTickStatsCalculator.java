package com.zoosool.analyze;

import com.zoosool.enums.TickAction;
import com.zoosool.model.TickEvent;

import java.math.BigDecimal;
import java.util.Objects;

public final class StepNormalizingTickStatsCalculator implements TickStatsCalculator {

    private final TickStatsCalculator delegate;

    private BigDecimal lastRawQuote = null;
    private long level = 0;

    public StepNormalizingTickStatsCalculator(TickStatsCalculator delegate) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
    }

    public static boolean isNativeStepSymbol(String symbol) {
        return symbol != null && symbol.startsWith("stpRNG");
    }

    @Override
    public void onEvent(TickEvent event) {
        Objects.requireNonNull(event, "event");

        if (event.action() != TickAction.TICK) {
            if (event.action() == TickAction.RESET) {
                lastRawQuote = null;
                level = 0;
            }
            delegate.onEvent(event);
            return;
        }

        BigDecimal raw = parse(event.quote());
        if (raw == null) {
            return;
        }

        if (lastRawQuote != null) {
            level += raw.compareTo(lastRawQuote);
        }
        lastRawQuote = raw;

        delegate.onEvent(new TickEvent(event.symbol(), event.action(), Long.toString(level), event.receivedAt()));
    }

    @Override
    public void onStart() {
        delegate.onStart();
    }

    @Override
    public void onStop() {
        delegate.onStop();
    }

    private static BigDecimal parse(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(text.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
