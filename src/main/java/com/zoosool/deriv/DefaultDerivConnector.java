package com.zoosool.deriv;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zoosool.analyze.TickHandler;
import com.zoosool.config.DerivAppConfig;
import com.zoosool.model.ActiveSymbol;
import com.zoosool.model.DerivConnection;
import com.zoosool.model.DerivSession;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

public final class DefaultDerivConnector implements DerivConnector {

    private final DerivAppConfig cfg;
    private final Consumer<String> log;
    private final ConnectionStateController state;
    private final Executor connectExecutor;
    private final DerivTickSubscriptionsService tickSubscriptions;
    private final DerivBalanceSubscriptionsService derivBalanceSubscriptionsService;
    private final TickHandler tickHandler;
    private final BalanceHandler balanceHandler;

    private static final long[] RECONNECT_BACKOFF_MILLIS = {0, 1_000, 2_000, 4_000, 8_000, 15_000};
    private static final long RECONNECT_JITTER_MILLIS = 250;
    private static final long AUTHORIZE_TIMEOUT_SECONDS = 10;
    private static final long CONNECT_STEP_TIMEOUT_SECONDS = 15;

    private final ObjectMapper mapper = new ObjectMapper();
    private final Object swapLock = new Object();

    private final ScheduledExecutorService reconnectScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "deriv-reconnect");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean reconnectScheduled = new AtomicBoolean(false);
    private final AtomicInteger reconnectAttempt = new AtomicInteger(0);

    private volatile DerivWsClient ws;
    private volatile DerivSession session;

    private volatile CompletableFuture<DerivSession> connectingFuture;

    public DefaultDerivConnector(
            DerivAppConfig cfg,
            Consumer<String> log,
            ConnectionStateController state,
            Executor connectExecutor,
            TickHandler tickHandler,
            DerivTickSubscriptionsService tickSubscriptions,
            DerivBalanceSubscriptionsService derivBalanceSubscriptionsService,
            BalanceHandler balanceHandler
    ) {
        this.cfg = Objects.requireNonNull(cfg, "cfg");
        this.log = Objects.requireNonNull(log, "log");
        this.state = Objects.requireNonNull(state, "state");
        this.connectExecutor = Objects.requireNonNull(connectExecutor, "connectExecutor");
        this.tickHandler = Objects.requireNonNull(tickHandler, "tickHandler");
        this.tickSubscriptions = Objects.requireNonNull(tickSubscriptions, "tickSubscriptions");
        this.balanceHandler = Objects.requireNonNull(balanceHandler, "balanceHandler");
        this.derivBalanceSubscriptionsService = derivBalanceSubscriptionsService;
    }

    @Override
    public ConnectionState state() {
        return state.get();
    }

    @Override
    public CompletableFuture<DerivSession> ping() {
        ConnectionState st = state.get();

        if (st == ConnectionState.CLOSED) {
            return CompletableFuture.failedFuture(new IllegalStateException("Connector is CLOSED"));
        }

        if (st == ConnectionState.CONNECTING) {
            CompletableFuture<DerivSession> f = connectingFuture;
            return (f != null)
                    ? f
                    : CompletableFuture.failedFuture(new IllegalStateException("CONNECTING without future"));
        }

        if (st == ConnectionState.CONNECTED) {
            try {
                DerivWsClient cur = this.ws;
                if (cur == null || !cur.isOpen()) {
                    invalidate(new IllegalStateException("WS is not open"), "ping/open-check");
                    return CompletableFuture.failedFuture(new IllegalStateException("WS is not open"));
                }
                ObjectNode ping = mapper.createObjectNode();
                ping.put("ping", 1);
                cur.send(ping.toString());
            } catch (Exception ex) {
                invalidate(ex, "ping/send");
                return CompletableFuture.failedFuture(ex);
            }

            DerivSession s = this.session;
            if (s == null) {
                invalidate(new IllegalStateException("Session is null in CONNECTED"), "ping/session-null");
                return CompletableFuture.failedFuture(new IllegalStateException("Session is not ready"));
            }
            return CompletableFuture.completedFuture(s);
        }

        if (!state.compareAndSet(ConnectionState.DISCONNECTED, ConnectionState.CONNECTING, "ping/start-connect")) {
            return ping();
        }

        CompletableFuture<DerivSession> f = new CompletableFuture<>();
        connectingFuture = f;

        CompletableFuture.runAsync(() -> doConnect(f), connectExecutor);

        return f;
    }

    private void doConnect(CompletableFuture<DerivSession> f) {
        final DerivConnection derivConnection;
        try {
            if (state.get() == ConnectionState.CLOSED) {
                f.completeExceptionally(new IllegalStateException("Connector is CLOSED"));
                return;
            }
            derivConnection = DerivWebSocketClientFactory.getClient(cfg, log, tickHandler, balanceHandler);
        } catch (Throwable ex) {
            onConnectFailed(f, ex);
            return;
        }

        final DerivWsClient wsLocal = derivConnection.ws();
        try {
            wsLocal.setDisconnectListener((where, ex) -> {
                if (wsLocal == this.ws) {
                    invalidate(ex, "ws/" + where);
                }
            });
            wsLocal.connect();

            wsLocal.authorized().copy()
                    .orTimeout(AUTHORIZE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .join();

            DerivSession newSession = loadActiveSymbols(wsLocal)
                    .thenApply(list -> new DerivSession(derivConnection.currency(), list))
                    .orTimeout(CONNECT_STEP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .join();

            tickHandler.onReconnect("connect/new-session");

            tickSubscriptions.subscribeAll(wsLocal, newSession.stepIndices())
                    .orTimeout(CONNECT_STEP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .join();
            derivBalanceSubscriptionsService.subscribe(wsLocal)
                    .orTimeout(CONNECT_STEP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .join();

            DerivWsClient oldWs;
            synchronized (swapLock) {
                oldWs = this.ws;
                this.ws = wsLocal;
                this.session = newSession;
            }

            if (oldWs != null) {
                try { oldWs.close(); } catch (Exception ignore) {}
            }

            connectingFuture = null;
            if (!state.compareAndSet(ConnectionState.CONNECTING, ConnectionState.CONNECTED, "connect/success")) {
                try { wsLocal.close(); } catch (Exception ignore) {}
                f.completeExceptionally(new IllegalStateException("Connector state changed during connect: " + state.get()));
                return;
            }
            reconnectAttempt.set(0);
            f.complete(newSession);

            if (!wsLocal.isOpen()) {
                invalidate(new IllegalStateException("WS closed right after connect"), "connect/closed-after-success");
            }

        } catch (Throwable ex) {
            try { wsLocal.close(); } catch (Exception ignore) {}
            onConnectFailed(f, ex);
        }
    }

    private void onConnectFailed(CompletableFuture<DerivSession> f, Throwable ex) {
        connectingFuture = null;
        if (state.get() != ConnectionState.CLOSED) {
            state.set(ConnectionState.DISCONNECTED, "connect/fail");
            reconnectAttempt.incrementAndGet();
            log.accept("❗ connect failed: " + unwrap(ex));
            scheduleReconnect("connect/fail");
        }
        f.completeExceptionally(ex);
    }

    private void scheduleReconnect(String reason) {
        if (state.get() == ConnectionState.CLOSED) return;
        if (!reconnectScheduled.compareAndSet(false, true)) return;

        int attempt = reconnectAttempt.get();
        long base = RECONNECT_BACKOFF_MILLIS[Math.min(attempt, RECONNECT_BACKOFF_MILLIS.length - 1)];
        long delay = base + ThreadLocalRandom.current().nextLong(RECONNECT_JITTER_MILLIS + 1);

        log.accept("🔁 reconnect scheduled in " + delay + "ms attempt=" + (attempt + 1) + " reason=" + reason);

        try {
            reconnectScheduler.schedule(() -> {
                reconnectScheduled.set(false);
                if (state.get() == ConnectionState.DISCONNECTED) {
                    ping().exceptionally(e -> null);
                }
            }, delay, TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            reconnectScheduled.set(false);
        }
    }

    private CompletableFuture<List<ActiveSymbol>> loadActiveSymbols(DerivWsClient ws) {
        ObjectNode req = mapper.createObjectNode();
        req.put("active_symbols", "brief");

        return ws.sendRequest(req).thenApply(resp -> {
            JsonNode list = resp.path("active_symbols");
            if (!list.isArray()) {
                throw new IllegalStateException("active_symbols not array: " + resp);
            }

//            if (list.size() > 0) {
//                System.out.println("active_symbols[0] raw: " + list.get(0).toPrettyString());
//            }

            List<ActiveSymbol> out = new ArrayList<>();
            for (JsonNode s : list) {
                String symbol = s.path("underlying_symbol").asText(null);
                if (symbol == null || symbol.isBlank()) continue;

                String display = s.path("underlying_symbol_name").asText("");
                if (display.isBlank()) display = symbol;

                out.add(new ActiveSymbol(symbol, display));
            }

            if (out.isEmpty()) {
                throw new IllegalStateException(
                        "active_symbols is empty — проверь имена полей в active_symbols[0] raw выше");
            }
            return out;
        });
    }

    @Override
    public CompletableFuture<JsonNode> sendRequest(ObjectNode req) {
        Objects.requireNonNull(req, "req");

        ConnectionState st = state.get();
        if (st != ConnectionState.CONNECTED) {
            ApiErrorConsole.error("not sent, connection " + st + " request=" + req);
            return CompletableFuture.failedFuture(new IllegalStateException("Not connected: " + st));
        }

        DerivWsClient cur = this.ws;
        if (cur == null || !cur.isOpen()) {
            ApiErrorConsole.error("not sent, WS is not open request=" + req);
            invalidate(new IllegalStateException("WS is not open"), "sendRequest/open-check");
            return CompletableFuture.failedFuture(new IllegalStateException("WS is not open"));
        }

        CompletableFuture<JsonNode> f = cur.sendRequest(req);
        return f.whenComplete((resp, ex) -> {
            if (ex != null && !(unwrap(ex) instanceof DerivApiException)) {
                invalidate(ex, "sendRequest");
            }
        });
    }

    @Override
    public void invalidate(Throwable cause, String where) {
        ConnectionState st = state.get();

        if (st == ConnectionState.CLOSED || st == ConnectionState.CONNECTING) return;
        if (st == ConnectionState.DISCONNECTED) return;

        boolean changed = state.compareAndSet(ConnectionState.CONNECTED, ConnectionState.DISCONNECTED, "invalidate/" + where);
        if (!changed) return;

        try {
            tickHandler.onReconnect("invalidate/" + where);
        } catch (Exception ignore) {
            // Do not let stats pipeline affect reconnect logic.
        }

        DerivWsClient cur = this.ws;
        if (cur != null) {
            try { cur.close(); } catch (Exception ignore) {}
        }

        scheduleReconnect("invalidate/" + where);
    }

    @Override
    public void close() {
        if (state.get() == ConnectionState.CLOSED) return;

        state.set(ConnectionState.CLOSED, "close");

        CompletableFuture<DerivSession> cf = connectingFuture;
        if (cf != null) {
            cf.completeExceptionally(new CancellationException("Connector closed"));
        }
        connectingFuture = null;

        try {
            tickHandler.onReconnect("close");
        } catch (Exception ignore) {
            // ignore
        }

        DerivWsClient cur = this.ws;
        if (cur != null) {
            try { cur.close(); } catch (Exception ignore) {}
        }

        reconnectScheduler.shutdownNow();

        session = null;
        ws = null;
    }

    private static Throwable unwrap(Throwable ex) {
        Throwable t = ex;
        while ((t instanceof java.util.concurrent.CompletionException
                || t instanceof java.util.concurrent.ExecutionException) && t.getCause() != null) {
            t = t.getCause();
        }
        return t;
    }
}
