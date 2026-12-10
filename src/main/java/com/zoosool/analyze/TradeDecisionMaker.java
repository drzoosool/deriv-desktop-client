package com.zoosool.analyze;

import com.zoosool.model.TickStatsSnapshot;

public interface TradeDecisionMaker {

    void decideAndTrade(String symbol, TickStatsSnapshot snapshot);
}
