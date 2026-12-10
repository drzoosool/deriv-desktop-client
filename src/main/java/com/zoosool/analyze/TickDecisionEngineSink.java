package com.zoosool.analyze;

import com.zoosool.model.TickStatsSnapshot;

import java.util.Objects;

public final class TickDecisionEngineSink implements TickStatsSink, Resetable {

    private final TickStatsSink downstream;
    private final TradeDecisionMaker tradeDecisionMaker;

    public TickDecisionEngineSink(TickStatsSink downstream, TradeDecisionMaker tradeDecisionMaker) {
        this.downstream = Objects.requireNonNull(downstream, "downstream");
        this.tradeDecisionMaker = Objects.requireNonNull(tradeDecisionMaker, "tradeDecisionMaker");
    }

    @Override
    public void onSnapshot(TickStatsSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");

        tradeDecisionMaker.decideAndTrade(snapshot.symbol(), snapshot);

        downstream.onSnapshot(snapshot);
    }

    @Override
    public void reset() {
        if (downstream instanceof Resetable r) {
            r.reset();
        }
    }
}
