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
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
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
    private static final long ROTATE_AFTER_MILLIS = 55 * 60_000L;
    private static final long ROTATE_RETRY_MILLIS = 60_000L;
    private static final long OLD_WS_DRAIN_MAX_MILLIS = 15_000L;
    private static final long OLD_WS_DRAIN_POLL_MILLIS = 250L;

    private final ObjectMapper mapper = new ObjectMapper();
    private final Object swapLock = new Object();

    private final ScheduledExecutorService reconnectScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "deriv-reconnect");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean reconnectScheduled = new AtomicBoolean(false);
    private final AtomicInteger reconnectAttempt = new AtomicInteger(0);
    private final AtomicLong connectionGen = new AtomicLong(0);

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

    private record BuiltConnection(DerivWsClient ws, DerivSession session) { }

    private BuiltConnection buildConnection(boolean rotation) {
        DerivConnection derivConnection;
        try {
            derivConnection = DerivWebSocketClientFactory.getClient(cfg, log, tickHandler, balanceHandler);
        } catch (RuntimeException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new java.util.concurrent.CompletionException(ex);
        }
        DerivWsClient wsLocal = derivConnection.ws();
        try {
            wsLocal.setPushesMuted(rotation);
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

            if (!rotation) {
                tickHandler.onReconnect("connect/new-session");
            }

            tickSubscriptions.subscribeAll(wsLocal, newSession.stepIndices())
                    .orTimeout(CONNECT_STEP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .join();
            derivBalanceSubscriptionsService.subscribe(wsLocal)
                    .orTimeout(CONNECT_STEP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .join();

            return new BuiltConnection(wsLocal, newSession);
        } catch (Throwable ex) {
            try { wsLocal.close(); } catch (Exception ignore) {}
            throw ex;
        }
    }

    private void doConnect(CompletableFuture<DerivSession> f) {
        final BuiltConnection built;
        try {
            if (state.get() == ConnectionState.CLOSED) {
                f.completeExceptionally(new IllegalStateException("Connector is CLOSED"));
                return;
            }
            built = buildConnection(false);
        } catch (Throwable ex) {
            onConnectFailed(f, ex);
            return;
        }

        final DerivWsClient wsLocal = built.ws();
        try {
            DerivWsClient oldWs;
            synchronized (swapLock) {
                oldWs = this.ws;
                this.ws = wsLocal;
                this.session = built.session();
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
            long gen = connectionGen.incrementAndGet();
            scheduleRotation(gen, ROTATE_AFTER_MILLIS);
            f.complete(built.session());

            if (!wsLocal.isOpen()) {
                invalidate(new IllegalStateException("WS closed right after connect"), "connect/closed-after-success");
            }

        } catch (Throwable ex) {
            try { wsLocal.close(); } catch (Exception ignore) {}
            onConnectFailed(f, ex);
        }
    }

    private void scheduleRotation(long gen, long delayMillis) {
        try {
            reconnectScheduler.schedule(() -> {
                try {
                    connectExecutor.execute(() -> rotate(gen));
                } catch (RejectedExecutionException ignore) {
                }
            }, delayMillis, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException ignore) {
        }
    }

    private boolean isCurrent(long gen) {
        return connectionGen.get() == gen && state.get() == ConnectionState.CONNECTED;
    }

    private void rotate(long gen) {
        if (!isCurrent(gen)) return;

        log.accept("🔄 planned WS rotation started gen=" + gen);
        long t0 = System.nanoTime();

        BuiltConnection built;
        try {
            built = buildConnection(true);
        } catch (Throwable ex) {
            log.accept("❗ planned WS rotation failed: " + unwrap(ex) + " — retry in " + ROTATE_RETRY_MILLIS + "ms");
            if (isCurrent(gen)) {
                scheduleRotation(gen, ROTATE_RETRY_MILLIS);
            }
            return;
        }

        DerivWsClient newWs = built.ws();
        DerivWsClient oldWs;
        long newGen;
        synchronized (swapLock) {
            if (!isCurrent(gen)) {
                try { newWs.close(); } catch (Exception ignore) {}
                log.accept("🔄 planned WS rotation aborted: connection changed meanwhile");
                return;
            }
            oldWs = this.ws;
            if (oldWs != null) {
                oldWs.setPushesMuted(true);
            }
            newWs.setPushesMuted(false);
            this.ws = newWs;
            this.session = built.session();
            newGen = connectionGen.incrementAndGet();
        }

        log.accept("🔄 planned WS rotation done in " + ((System.nanoTime() - t0) / 1_000_000) + "ms gen=" + newGen);
        scheduleRotation(newGen, ROTATE_AFTER_MILLIS);

        if (!newWs.isOpen()) {
            invalidate(new IllegalStateException("WS closed right after rotation"), "rotate/closed-after-success");
        }

        if (oldWs != null) {
            drainAndClose(oldWs, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(OLD_WS_DRAIN_MAX_MILLIS));
        }
    }

    private void drainAndClose(DerivWsClient oldWs, long deadlineNanos) {
        if (!oldWs.isOpen()) return;
        if (oldWs.pendingCount() == 0 || System.nanoTime() >= deadlineNanos) {
            try { oldWs.close(); } catch (Exception ignore) {}
            return;
        }
        try {
            reconnectScheduler.schedule(() -> drainAndClose(oldWs, deadlineNanos),
                    OLD_WS_DRAIN_POLL_MILLIS, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException ex) {
            try { oldWs.close(); } catch (Exception ignore) {}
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
            if (ex == null || cur != this.ws) return;
            Throwable t = unwrap(ex);
            if (!(t instanceof DerivApiException apiEx)) {
                invalidate(ex, "sendRequest");
            } else if (apiEx.isServerClosing()) {
                invalidate(ex, "sendRequest/" + apiEx.code());
            }
        });
    }

    @Override
    public void invalidate(Throwable cause, String where) {
        ConnectionState st = state.get();

        if (st == ConnectionState.CLOSED || st == ConnectionState.CONNECTING) return;
        if (st == ConnectionState.DISCONNECTED) return;

        DerivWsClient cur;
        synchronized (swapLock) {
            boolean changed = state.compareAndSet(ConnectionState.CONNECTED, ConnectionState.DISCONNECTED, "invalidate/" + where);
            if (!changed) return;
            connectionGen.incrementAndGet();
            cur = this.ws;
        }

        try {
            tickHandler.onReconnect("invalidate/" + where);
        } catch (Exception ignore) {
            // Do not let stats pipeline affect reconnect logic.
        }

        if (cur != null) {
            try { cur.close(); } catch (Exception ignore) {}
        }

        scheduleReconnect("invalidate/" + where);
    }

    @Override
    public void close() {
        if (state.get() == ConnectionState.CLOSED) return;

        state.set(ConnectionState.CLOSED, "close");
        connectionGen.incrementAndGet();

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
