package com.zoosool.enums;

public enum ChartChannel {
    BB("BB", "#64748b"),
    EMA_BB("EMA-BB", "#2563eb"),
    SMOOTH_BB("Smooth BB", "#0d9488"),
    KELTNER("Keltner", "#ea580c"),
    LINREG("LinReg", "#9333ea"),
    DONCHIAN("Donchian", "#16a34a");

    private final String label;
    private final String color;

    ChartChannel(String label, String color) {
        this.label = label;
        this.color = color;
    }

    public String label() {
        return label;
    }

    public String color() {
        return color;
    }
}
