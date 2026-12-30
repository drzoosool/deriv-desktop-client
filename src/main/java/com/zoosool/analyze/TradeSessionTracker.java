package com.zoosool.analyze;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zoosool.deriv.DerivTradingService;
import com.zoosool.model.ActiveSymbol;
import com.zoosool.model.Balance;
import com.zoosool.model.Contract;
import com.zoosool.model.PnlSummary;
import com.zoosool.state.TradeWindowState;
import com.zoosool.window.TickChartView;

import java.io.BufferedWriter;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Function;

public final class TradeSessionTracker implements AutoCloseable {

    private static final DateTimeFormatter FILE_TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private static final class Session {
        final long id;
        final long startMs;
        final String symbol;
        final BigDecimal startBalance;
        int trades;
        boolean stopped;

        Session(long id, long startMs, String symbol, BigDecimal startBalance) {
            this.id = id;
            this.startMs = startMs;
            this.symbol = symbol;
            this.startBalance = startBalance;
        }
    }

    private final ObjectMapper mapper = new ObjectMapper();
    private final Path dir;
    private final Function<String, TickChartView.DrawnSeries> drawn;
    private final Consumer<String> log;
    private final ExecutorService writerExec;

    private BufferedWriter writer;

    private final AtomicLong sessionSeq = new AtomicLong();
    private final AtomicLong tradeSeq = new AtomicLong();

    private TradeWindowState state;
    private volatile boolean journalEnabled;
    private volatile long lastDirectionChangeMs;

    private Session session;
    private BigDecimal appStartBalance;
    private BigDecimal lastBalance;
    private int totalTrades;
    private BigDecimal peakBalance;
    private long anchorSessionId;

    public TradeSessionTracker(Path dir, Function<String, TickChartView.DrawnSeries> drawn, Consumer<String> log) {
        this.dir = Objects.requireNonNull(dir, "dir");
        this.drawn = Objects.requireNonNull(drawn, "drawn");
        this.log = Objects.requireNonNull(log, "log");
        this.writerExec = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "trade-journal-writer");
            t.setDaemon(true);
            return t;
        });
    }

    public void bind(TradeWindowState state) {
        this.state = Objects.requireNonNull(state, "state");
        journalEnabled = state.isJournalEnabled();

        state.journalEnabledProperty().addListener((obs, oldV, newV) -> journalEnabled = newV);

        state.autoTradeEnabledProperty().addListener((obs, oldV, newV) -> {
            if (newV) startSession();
            else stopSession();
        });

        state.directionProperty().addListener((obs, oldV, newV) -> {
            long now = System.currentTimeMillis();
            lastDirectionChangeMs = now;
            ObjectNode n = mapper.createObjectNode();
            n.put("type", "DIRECTION");
            synchronized (this) {
                n.put("session", session == null || session.stopped ? 0 : session.id);
            }
            n.put("atMs", now);
            n.put("from", String.valueOf(oldV));
            n.put("to", String.valueOf(newV));
            write(n);
        });

        publish();
    }

    private void startSession() {
        long pressMs = System.currentTimeMillis();
        ActiveSymbol asset = state.getSelectedAsset();
        String symbol = asset == null ? null : asset.symbol();

        Session prev;
        Session s;
        BigDecimal balanceNow;
        synchronized (this) {
            prev = session;
            balanceNow = lastBalance;
            s = new Session(sessionSeq.incrementAndGet(), pressMs, symbol, balanceNow);
            session = s;
            if (balanceNow != null && (peakBalance == null || balanceNow.compareTo(peakBalance) > 0)) {
                peakBalance = balanceNow;
                anchorSessionId = s.id;
            }
        }

        if (prev != null) logSessionResult(prev, balanceNow, "NEXT_SESSION");

        ObjectNode n = mapper.createObjectNode();
        n.put("type", "SESSION_START");
        n.put("session", s.id);
        n.put("pressMs", pressMs);
        n.put("symbol", symbol);
        n.put("direction", String.valueOf(state.getDirection()));
        n.put("lastDirectionChangeMs", lastDirectionChangeMs);
        n.put("stake", state.getStake());
        n.put("basis", state.getBasis());
        n.put("allowEquals", state.isAllowEquals());
        n.put("plannedTrades", state.getDuration());
        putDecimal(n, "balance", balanceNow);

        if (journalEnabled) {
            TickChartView.DrawnSeries series = drawn.apply(symbol);
            n.put("historyTicks", series.prices().length);
            ArrayNode prices = n.putArray("history");
            for (double v : series.prices()) addNumber(prices, v);
            ObjectNode mas = n.putObject("ma");
            for (int p = 0; p < series.maPeriods().length; p++) {
                ArrayNode a = mas.putArray(String.valueOf(series.maPeriods()[p]));
                for (double v : series.maValues()[p]) addNumber(a, v);
            }
        }
        write(n);

        publish();
    }

    private void stopSession() {
        long now = System.currentTimeMillis();
        Session s;
        BigDecimal balanceNow;
        synchronized (this) {
            s = session;
            if (s == null || s.stopped) return;
            s.stopped = true;
            balanceNow = lastBalance;
        }

        ObjectNode n = mapper.createObjectNode();
        n.put("type", "SESSION_STOP");
        n.put("session", s.id);
        n.put("pressMs", now);
        n.put("durationMs", now - s.startMs);
        n.put("trades", s.trades);
        putDecimal(n, "balance", balanceNow);
        putDecimal(n, "profitAtStop", diff(balanceNow, s.startBalance));
        write(n);

        publish();
    }

    public void track(
            String symbol,
            DerivTradingService.Direction dir,
            Contract contract,
            Double triggerQuote,
            long sendMs,
            CompletableFuture<DerivTradingService.BuyAck> buyF) {

        long seq = tradeSeq.incrementAndGet();
        long sessionId;
        synchronized (this) {
            sessionId = session == null ? 0 : session.id;
        }

        buyF.whenComplete((ack, ex) -> {
            long ackMs = System.currentTimeMillis();

            ObjectNode n = mapper.createObjectNode();
            n.put("type", "TRADE");
            n.put("session", sessionId);
            n.put("seq", seq);
            n.put("symbol", symbol);
            n.put("direction", String.valueOf(dir));
            n.put("stake", contract.stake());
            n.put("allowEquals", contract.allowEquals());
            if (triggerQuote != null) n.put("triggerQuote", triggerQuote); else n.putNull("triggerQuote");
            n.put("sendMs", sendMs);
            n.put("ackMs", ackMs);
            n.put("buyLatencyMs", ackMs - sendMs);

            if (ex != null || ack == null) {
                n.put("error", "buy: " + describe(ex));
                write(n);
                return;
            }

            n.put("contractId", ack.contractId());
            n.put("contractType", ack.contractType());
            n.put("buyPrice", ack.buyPrice());
            n.put("payout", ack.payout());
            n.put("purchaseTime", ack.purchaseTime());
            write(n);

            synchronized (this) {
                if (session != null && session.id == sessionId) session.trades++;
                totalTrades++;
            }
            publish();
        });
    }

    public void onBalance(Balance b) {
        if (b == null) return;
        BigDecimal amount = BigDecimal.valueOf(b.amount());
        synchronized (this) {
            if (appStartBalance == null) appStartBalance = amount;
            lastBalance = amount;
        }

        ObjectNode n = mapper.createObjectNode();
        n.put("type", "BALANCE");
        n.put("atMs", System.currentTimeMillis());
        n.put("balance", amount);
        write(n);

        publish();
    }

    private void logSessionResult(Session s, BigDecimal balanceNow, String reason) {
        BigDecimal profit = diff(balanceNow, s.startBalance);
        BigDecimal fromAnchor;
        long anchorId;
        synchronized (this) {
            fromAnchor = diff(balanceNow, peakBalance);
            anchorId = anchorSessionId;
        }
        log.accept("📊 SESSION #" + s.id + " " + (s.symbol == null ? "" : s.symbol)
                + " trades=" + s.trades
                + " profit=" + (profit == null ? "?" : profit.toPlainString())
                + " fromPeak(" + (anchorId == 0 ? "start" : "#" + anchorId) + ")="
                + (fromAnchor == null ? "?" : fromAnchor.toPlainString()));

        ObjectNode n = mapper.createObjectNode();
        n.put("type", "SESSION_RESULT");
        n.put("session", s.id);
        n.put("atMs", System.currentTimeMillis());
        n.put("reason", reason);
        n.put("trades", s.trades);
        putDecimal(n, "startBalance", s.startBalance);
        putDecimal(n, "endBalance", balanceNow);
        putDecimal(n, "profit", profit);
        n.put("anchorSession", anchorId);
        putDecimal(n, "fromAnchor", fromAnchor);
        write(n);
    }

    private void publish() {
        TradeWindowState st = state;
        if (st == null) return;
        PnlSummary summary;
        synchronized (this) {
            Session s = session;
            summary = new PnlSummary(
                    s == null ? 0 : s.id,
                    s != null && !s.stopped,
                    s == null ? 0 : s.trades,
                    s == null ? null : diff(lastBalance, s.startBalance),
                    totalTrades,
                    diff(lastBalance, appStartBalance),
                    anchorSessionId,
                    diff(lastBalance, peakBalance));
        }
        st.setPnl(summary);
    }

    private static BigDecimal diff(BigDecimal now, BigDecimal start) {
        return now == null || start == null ? null : now.subtract(start);
    }

    private static void putDecimal(ObjectNode n, String key, BigDecimal v) {
        if (v == null) n.putNull(key); else n.put(key, v);
    }

    private void write(ObjectNode n) {
        if (!journalEnabled) return;
        String line;
        try {
            line = mapper.writeValueAsString(n);
        } catch (Exception e) {
            log.accept("⚠️ trade journal serialize failed: " + e);
            return;
        }
        try {
            writerExec.execute(() -> writeLine(line));
        } catch (Exception ignored) {
        }
    }

    private void writeLine(String line) {
        try {
            if (writer == null) {
                Files.createDirectories(dir);
                Path file = dir.resolve("journal-" + LocalDateTime.now().format(FILE_TS) + ".jsonl");
                writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                log.accept("📒 trade journal file: " + file.toAbsolutePath());
            }
            writer.write(line);
            writer.newLine();
            writer.flush();
        } catch (IOException e) {
            log.accept("⚠️ trade journal write failed: " + e);
        }
    }

    private static void addNumber(ArrayNode a, double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) a.addNull();
        else a.add(v);
    }

    private static String describe(Throwable ex) {
        if (ex == null) return "null ack";
        Throwable t = ex;
        while (t instanceof CompletionException && t.getCause() != null) t = t.getCause();
        String msg = t.getMessage();
        return t.getClass().getSimpleName() + (msg == null ? "" : ": " + msg);
    }

    @Override
    public void close() {
        Session s;
        BigDecimal balanceNow;
        synchronized (this) {
            s = session;
            balanceNow = lastBalance;
        }
        if (s != null) logSessionResult(s, balanceNow, "APP_STOP");

        writerExec.execute(() -> {
            try {
                if (writer != null) writer.close();
            } catch (IOException ignored) {
            }
        });
        writerExec.shutdown();
        try {
            if (!writerExec.awaitTermination(3, TimeUnit.SECONDS)) writerExec.shutdownNow();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            writerExec.shutdownNow();
        }
    }
}
