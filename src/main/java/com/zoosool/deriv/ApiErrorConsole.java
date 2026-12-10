package com.zoosool.deriv;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

public final class ApiErrorConsole {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");

    private ApiErrorConsole() {
    }

    public static void apiError(JsonNode response, String sentRequest) {
        JsonNode err = response.path("error");

        StringBuilder sb = new StringBuilder()
                .append("[API ERROR] ")
                .append(err.path("code").asText("?"))
                .append(": ")
                .append(err.path("message").asText(err.toString()));

        JsonNode details = err.path("details");
        if (!details.isMissingNode() && !details.isNull()) {
            sb.append(" details=").append(details);
        }

        String msgType = response.path("msg_type").asText("");
        if (!msgType.isBlank()) {
            sb.append(" msg_type=").append(msgType);
        }

        if (sentRequest != null) {
            sb.append(" request=").append(sentRequest);
        } else if (response.has("echo_req")) {
            sb.append(" echo_req=").append(response.get("echo_req"));
        }

        print(sb.toString());
    }

    public static void error(String message) {
        print("[ERROR] " + message);
    }

    private static void print(String line) {
        System.err.println(LocalTime.now().format(TIME) + " " + line);
    }
}
