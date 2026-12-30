package com.zoosool;

import com.zoosool.analyze.*;
import com.zoosool.config.DerivAppConfig;
import com.zoosool.deriv.*;
import com.zoosool.model.DerivSession;
import com.zoosool.state.TradeWindowState;
import com.zoosool.window.AppLogView;
import com.zoosool.window.DerivClientMainWindow;
import com.zoosool.window.TickChartView;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.stage.Stage;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class DerivDesktopClientApp extends Application {

    private DerivClientMainWindow derivClientMainWindow;
    private final AppLogView appLogView = new AppLogView();
    private TradeSessionTracker tradeJournal;

    private ExecutorService appIoExecutor;
    private ScheduledExecutorService pingScheduler;
    private ScheduledExecutorService diagScheduler;

    private ExecutorService tickStatsExecutor;
    private TickEventRouterService tickEventRouterService;

    private DerivConnector connector;
    private TickChartView chartView;

    private volatile Thread fxAppThread;
    private volatile boolean fxWatchdogRunning = false;
    private Thread fxWatchdogThread;

    @Override
    public void init() {
        DerivAppConfig cfg = DerivAppConfig.load(Path.of("config.deriv.properties"));
        TradeWindowState tradeWindowState = new TradeWindowState();

        appIoExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "app-io");
            t.setDaemon(true);
            return t;
        });

        ConnectionStateController state = new DefaultConnectionStateController(
                ConnectionState.DISCONNECTED,
                Platform::runLater,
                appLogView.logger()
        );

        tickStatsExecutor = Executors.newCachedThreadPool(newDaemonThreadFactory("tick-stats-"));

        DerivCurrencyHolder derivCurrencyHolder = new DerivCurrencyHolder();
        DerivConnectorHolder derivConnectorHolder = new DerivConnectorHolder();
        BalanceHolder balanceHolder = new BalanceHolder();

        DerivTradingService trading = new DerivTradingService(derivConnectorHolder, derivCurrencyHolder, appLogView.logger());

        chartView = new TickChartView(tradeWindowState, appLogView.logger());

        tradeJournal = new TradeSessionTracker(Path.of("trade-journal"), chartView::drawnSeries, appLogView.logger());
        tradeJournal.bind(tradeWindowState);

        MetronomeTradeDecisionMaker metronomeTradeDecisionMaker =
                new MetronomeTradeDecisionMaker(
                        trading, tradeWindowState,
                        chartView::setTradeMarker, chartView::clearTradeMarker,
                        tradeJournal);

        // раздаём снапшот и в статистику, и в график
        FanOutTickStatsSink uiSink = new FanOutTickStatsSink(chartView);

        TickDecisionEngineSink tickDecisionEngineSink = new TickDecisionEngineSink(uiSink, metronomeTradeDecisionMaker);
        TickStatsCalculatorFactory statsCalcFactory =
                symbol -> {
                    TickStatsCalculator calc = new DefaultTickStatsCalculator(symbol, tickDecisionEngineSink);
                    return StepNormalizingTickStatsCalculator.isNativeStepSymbol(symbol)
                            ? calc
                            : new StepNormalizingTickStatsCalculator(calc);
                };

        tickEventRouterService = new TickEventRouterService(
                appLogView.logger(),
                tickStatsExecutor,
                statsCalcFactory,
                256
        );

        TickHandler tickHandler = new TickHandler(appLogView.logger(), tickEventRouterService);
        BalanceHandler balanceHandler = new BalanceHandler(balanceHolder, b -> {
            tradeWindowState.setBalance(b);
            tradeJournal.onBalance(b);
        }, appLogView.logger());
        DerivTickSubscriptionsService derivTickSubscriptionsService = new DerivTickSubscriptionsService(appLogView.logger());
        DerivBalanceSubscriptionsService derivBalanceSubscriptionsService = new DerivBalanceSubscriptionsService(appLogView.logger());

        connector = new DefaultDerivConnector(
                cfg,
                appLogView.logger(),
                state,
                appIoExecutor,
                tickHandler,
                derivTickSubscriptionsService,
                derivBalanceSubscriptionsService,
                balanceHandler
        );


        DerivSession derivSession = connector.ping().join();
        tradeWindowState.setSymbols(derivSession.activeSymbols());

        derivCurrencyHolder.setCurrency(derivSession.currency());
        derivConnectorHolder.setConnector(connector);

        derivClientMainWindow = new DerivClientMainWindow(
                derivSession, appLogView, chartView, tradeWindowState);

        pingScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "app-ping");
            t.setDaemon(true);
            return t;
        });

        diagScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "diag-health");
            t.setDaemon(true);
            return t;
        });
        startHealthSampler(chartView);
    }

    /**
     * Периодический слепок здоровья JVM/приложения в diag-логи: используемая куча,
     * число живых потоков, дельта GC-пауз за интервал, число обработанных тиков
     * и размер пула tick-stats-воркеров. Не трогает FX-поток, пишет асинхронно.
     */
    private void startHealthSampler(TickChartView chartView) {
        ThreadMXBean threadBean = ManagementFactory.getThreadMXBean();
        var gcBeans = ManagementFactory.getGarbageCollectorMXBeans();
        Map<String, long[]> gcPrev = new HashMap<>();
        Runtime rt = Runtime.getRuntime();

        diagScheduler.scheduleAtFixedRate(() -> {
            try {
                long usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024);
                long maxMb = rt.maxMemory() / (1024 * 1024);
                int threadCount = threadBean.getThreadCount();

                StringBuilder gcInfo = new StringBuilder();
                for (GarbageCollectorMXBean gc : gcBeans) {
                    long count = gc.getCollectionCount();
                    long time = gc.getCollectionTime();
                    long[] prev = gcPrev.computeIfAbsent(gc.getName(), k -> new long[]{count, time});
                    long dCount = count - prev[0];
                    long dTime = time - prev[1];
                    prev[0] = count;
                    prev[1] = time;
                    gcInfo.append(" ").append(gc.getName().replace(" ", "_"))
                            .append("(+").append(dCount).append("col/+").append(dTime).append("ms)");
                }

                int tickPoolSize = (tickStatsExecutor instanceof java.util.concurrent.ThreadPoolExecutor tpe)
                        ? tpe.getPoolSize() : -1;

                appLogView.logger().accept("[HEALTH] heapUsedMb=" + usedMb + "/" + maxMb
                        + " liveThreads=" + threadCount
                        + " tickStatsPoolSize=" + tickPoolSize
                        + " ticksSeenByChart=" + chartView.getTotalTicksSeen()
                        + " gcDelta=" + gcInfo);
            } catch (Exception ex) {
                appLogView.logger().accept("[HEALTH] sampler FAILED: " + ex);
            }
        }, 15, 15, TimeUnit.SECONDS);
    }

    private void startFxWatchdog() {
        fxWatchdogRunning = true;
        fxWatchdogThread = new Thread(() -> {
            long lastSampledStallEpoch = 0L;
            while (fxWatchdogRunning) {
                try {
                    Thread.sleep(20);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return;
                }

                Thread fx = fxAppThread;
                long heartbeat = (chartView == null) ? 0L : chartView.getLastPulseNanos();
                if (fx == null || heartbeat == 0L) continue;

                long stallNanos = System.nanoTime() - heartbeat;
                if (stallNanos > 60_000_000L) {
                    StackTraceElement[] trace = fx.getStackTrace();
                    StringBuilder sb = new StringBuilder();
                    sb.append("[FX_STALL_STACK] stalledMsSoFar=").append(stallNanos / 1_000_000)
                            .append(" epoch=").append(heartbeat == lastSampledStallEpoch ? "same" : "new");
                    int limit = Math.min(trace.length, 20);
                    for (int i = 0; i < limit; i++) {
                        sb.append("\n    at ").append(trace[i]);
                    }
                    appLogView.logger().accept(sb.toString());
                    lastSampledStallEpoch = heartbeat;
                }
            }
        }, "fx-watchdog");
        fxWatchdogThread.setDaemon(true);
        fxWatchdogThread.start();
    }

    @Override
    public void start(Stage stage) {
        fxAppThread = Thread.currentThread();
        startFxWatchdog();

        stage.setTitle("Deriv Desktop Client (MVP)");

        Scene scene = new Scene(derivClientMainWindow.getVisualArea());

        scene.addEventFilter(
                javafx.scene.input.KeyEvent.KEY_PRESSED,
                derivClientMainWindow::handleHotkey
        );

        stage.setScene(scene);
        stage.setResizable(true);
        stage.setAlwaysOnTop(true);

        stage.show();

        Platform.runLater(() -> {
            scene.getRoot().applyCss();
            scene.getRoot().layout();
            stage.sizeToScene();
            derivClientMainWindow.releaseTextFocus();
        });

        // Periodic ping to keep connection alive + trigger reconnects when disconnected.
        // Note: ping() is non-blocking; it returns a future.
        pingScheduler.scheduleAtFixedRate(
                () -> connector.ping().exceptionally(ex -> null),
                10,
                20,
                TimeUnit.SECONDS
        );
    }

    @Override
    public void stop() {
        if (connector != null) {
            try {
                connector.close();
            } catch (Exception ignore) {
            }
        }

        if (tickEventRouterService != null) {
            tickEventRouterService.stopAllAndShutdown(TickEventRouterService.DurationLike.seconds(3));
            tickEventRouterService = null;
            tickStatsExecutor = null;
        } else if (tickStatsExecutor != null) {
            tickStatsExecutor.shutdownNow();
            tickStatsExecutor = null;
        }

        if (pingScheduler != null) {
            pingScheduler.shutdownNow();
            pingScheduler = null;
        }

        if (diagScheduler != null) {
            diagScheduler.shutdownNow();
            diagScheduler = null;
        }

        fxWatchdogRunning = false;
        if (fxWatchdogThread != null) {
            fxWatchdogThread.interrupt();
            fxWatchdogThread = null;
        }

        if (appIoExecutor != null) {
            appIoExecutor.shutdownNow();
            appIoExecutor = null;
        }

        if (tradeJournal != null) {
            tradeJournal.close();
            tradeJournal = null;
        }

        appLogView.close();
    }

    private static java.util.concurrent.ThreadFactory newDaemonThreadFactory(String prefix) {
        AtomicInteger idx = new AtomicInteger(1);
        return r -> {
            Thread t = new Thread(r, prefix + idx.getAndIncrement());
            t.setDaemon(true);
            return t;
        };
    }
}