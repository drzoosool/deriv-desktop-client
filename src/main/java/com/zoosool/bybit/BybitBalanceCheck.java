package com.zoosool.bybit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.file.Path;

public class BybitBalanceCheck {
    public static void main(String[] args) throws Exception {
        BybitDemoClient client = BybitDemoClient.fromConfig(Path.of("config.bybit.properties"));
        JsonNode root = new ObjectMapper().readTree(client.get("/v5/account/wallet-balance", "accountType=UNIFIED"));

        System.out.println("retCode=" + root.path("retCode").asText() + " retMsg=" + root.path("retMsg").asText());
        if (root.path("retCode").asInt(-1) != 0) {
            return;
        }

        for (JsonNode account : root.path("result").path("list")) {
            System.out.println("accountType=" + account.path("accountType").asText()
                    + " totalEquity=" + account.path("totalEquity").asText()
                    + " totalAvailableBalance=" + account.path("totalAvailableBalance").asText());
            for (JsonNode coin : account.path("coin")) {
                System.out.println("  " + coin.path("coin").asText()
                        + " walletBalance=" + coin.path("walletBalance").asText()
                        + " equity=" + coin.path("equity").asText());
            }
        }
    }
}
