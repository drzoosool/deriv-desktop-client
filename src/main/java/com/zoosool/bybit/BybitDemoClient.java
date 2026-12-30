package com.zoosool.bybit;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Properties;

public class BybitDemoClient {
    private static final String BASE = "https://api-demo.bybit.com";
    private static final String RECV_WINDOW = "5000";

    private final String apiKey;
    private final String apiSecret;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    public BybitDemoClient(String apiKey, String apiSecret) {
        if (!URI.create(BASE).getHost().startsWith("api-demo.")) {
            throw new IllegalStateException("Not a demo endpoint: " + BASE);
        }
        this.apiKey = apiKey;
        this.apiSecret = apiSecret;
    }

    public static BybitDemoClient fromConfig(Path path) {
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(path)) {
            p.load(in);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read config file: " + path.toAbsolutePath(), e);
        }
        return new BybitDemoClient(require(p, "bybit.api.key"), require(p, "bybit.api.secret"));
    }

    public String get(String path, String query) throws IOException, InterruptedException {
        HttpRequest req = signed(HttpRequest.newBuilder(URI.create(BASE + path + "?" + query)), query)
                .GET()
                .build();
        return http.send(req, HttpResponse.BodyHandlers.ofString()).body();
    }

    public String post(String path, String jsonBody) throws IOException, InterruptedException {
        HttpRequest req = signed(HttpRequest.newBuilder(URI.create(BASE + path)), jsonBody)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                .build();
        return http.send(req, HttpResponse.BodyHandlers.ofString()).body();
    }

    private HttpRequest.Builder signed(HttpRequest.Builder b, String payload) {
        String ts = String.valueOf(System.currentTimeMillis());
        return b.timeout(Duration.ofSeconds(10))
                .header("X-BAPI-API-KEY", apiKey)
                .header("X-BAPI-TIMESTAMP", ts)
                .header("X-BAPI-RECV-WINDOW", RECV_WINDOW)
                .header("X-BAPI-SIGN", hmac(ts + apiKey + RECV_WINDOW + payload));
    }

    private String hmac(String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(apiSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("HMAC failed", e);
        }
    }

    private static String require(Properties p, String key) {
        String v = p.getProperty(key);
        if (v == null || v.trim().isEmpty()) {
            throw new IllegalStateException("Missing required property: " + key);
        }
        return v.trim();
    }
}
