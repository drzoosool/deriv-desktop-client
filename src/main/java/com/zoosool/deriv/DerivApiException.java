package com.zoosool.deriv;

public class DerivApiException extends RuntimeException {

    private final String code;

    public DerivApiException(String message) {
        this(null, message);
    }

    public DerivApiException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String code() {
        return code;
    }

    public boolean isServerClosing() {
        return DerivWsClient.isConnectionLostCode(code);
    }
}
