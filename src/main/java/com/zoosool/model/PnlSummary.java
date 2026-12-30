package com.zoosool.model;

import java.math.BigDecimal;

public record PnlSummary(
        long sessionId,
        boolean sessionRunning,
        int sessionTrades,
        BigDecimal sessionProfit,
        int totalTrades,
        BigDecimal totalProfit,
        long anchorSessionId,
        BigDecimal fromAnchor
) {
    public static PnlSummary empty() {
        return new PnlSummary(0, false, 0, null, 0, null, 0, null);
    }
}
