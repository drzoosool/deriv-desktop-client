package com.zoosool.analyze;

import com.zoosool.deriv.DerivTradingService;
import com.zoosool.model.Contract;
import com.zoosool.model.TickStatsSnapshot;
import com.zoosool.state.TradeWindowState;
import javafx.application.Platform;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;

public final class MetronomeTradeDecisionMaker implements TradeDecisionMaker {

    private static final String DEFAULT_DURATION_UNIT = "t";

    private final DerivTradingService trading;
    private final TradeWindowState tradeWindowState;
    private final BiConsumer<String, Double> tradeMarker;
    private final TradeSessionTracker journal;

    private volatile boolean tradingEnabled;
    private volatile boolean firstTradeMarked = false;

    private final AtomicInteger remainingTrades = new AtomicInteger(0);
    private final AtomicLong enableGen = new AtomicLong(0);

    public MetronomeTradeDecisionMaker(
            DerivTradingService trading,
            TradeWindowState tradeWindowState,
            BiConsumer<String, Double> tradeMarker,
            Runnable tradeMarkerClearer,
            TradeSessionTracker journal) {

        this.trading = Objects.requireNonNull(trading, "trading");
        this.tradeWindowState = Objects.requireNonNull(tradeWindowState, "tradeWindowState");
        this.tradeMarker = Objects.requireNonNull(tradeMarker, "tradeMarker");
        Objects.requireNonNull(tradeMarkerClearer, "tradeMarkerClearer");
        this.journal = Objects.requireNonNull(journal, "journal");

        this.tradingEnabled = tradeWindowState.isAutoTradeEnabled();

        tradeWindowState.autoTradeEnabledProperty().addListener((obs, oldV, newV) -> {
            this.tradingEnabled = newV;
            this.firstTradeMarked = false;
            enableGen.incrementAndGet();
            if (newV) {
                remainingTrades.set(tradeWindowState.getDuration());
            } else {
                tradeMarkerClearer.run();
            }
        });
    }

    @Override
    public void decideAndTrade(String symbol, TickStatsSnapshot snapshot) {
        if (snapshot == null || !tradingEnabled) return;

        var selected = tradeWindowState.getSelectedAsset();
        if (selected == null || !selected.symbol().equals(symbol)) return;

        DerivTradingService.Direction dir = tradeWindowState.getDirection();
        if (dir == null) return;

        BigDecimal stake = parseStakeQuiet(tradeWindowState.getStake());
        if (stake == null) return;

        Contract contract = new Contract(
                symbol, stake, 1, DEFAULT_DURATION_UNIT,
                tradeWindowState.getBasis(), tradeWindowState.isAllowEquals());

        if (!tradingEnabled) return;

        if (remainingTrades.get() > 0) {
            long sendMs = System.currentTimeMillis();
            var buyF = trading.buyTracked(dir, contract);
            journal.track(symbol, dir, contract, snapshot.lastQuote(), sendMs, buyF);
            if (remainingTrades.decrementAndGet() == 0) {
                long gen = enableGen.get();
                Platform.runLater(() -> {
                    if (enableGen.get() == gen && tradeWindowState.isAutoTradeEnabled()) {
                        tradeWindowState.setAutoTradeEnabled(false);
                    }
                });
            }

            Double lastQuote = snapshot.lastQuote();
            if (!firstTradeMarked && lastQuote != null) {
                firstTradeMarked = true;
                tradeMarker.accept(symbol, lastQuote);
            }
        }
    }

    private static BigDecimal parseStakeQuiet(String raw) {
        if (raw == null || raw.isBlank()) return null;

        try {
            BigDecimal v = new BigDecimal(raw.trim());
            return v.signum() > 0 ? v : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
