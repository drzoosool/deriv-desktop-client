package com.zoosool.model;

import java.time.Instant;

public record Balance(double amount, String currency, String loginId, Instant at) {
}
