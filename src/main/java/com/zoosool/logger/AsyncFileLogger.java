// AsyncFileLogger.java
package com.zoosool.logger;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

public final class AsyncFileLogger {

    private static final DateTimeFormatter FILE_TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final DateTimeFormatter LINE_TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");

    private final ZoneId zone = ZoneId.systemDefault();
    private final ExecutorService io;

    // трогается только потоком io
    private BufferedWriter writer;

    public AsyncFileLogger(Path baseDir, String filePrefix) {
        Objects.requireNonNull(baseDir, "baseDir");
        Objects.requireNonNull(filePrefix, "filePrefix");

        ThreadFactory tf = r -> {
            Thread t = new Thread(r, "diag-logger");
            t.setDaemon(true);
            return t;
        };
        this.io = Executors.newSingleThreadExecutor(tf);

        String name = filePrefix + "-" + LocalDateTime.now(zone).format(FILE_TS) + ".log";
        Path file = baseDir.resolve(name);
        submit(() -> open(file));
    }

    public void log(String msg) {
        if (msg == null) return;
        String line = "[" + LocalDateTime.now(zone).format(LINE_TS) + "] " + msg;
        submit(() -> writeLine(line));
    }

    public void close() {
        submit(this::closeWriter);
        io.shutdown();
        try {
            if (!io.awaitTermination(5, TimeUnit.SECONDS)) io.shutdownNow();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            io.shutdownNow();
        }
    }

    // ── только поток io ──────────────────────────────────────────────

    private void open(Path file) {
        try {
            Files.createDirectories(file.getParent());
            writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ex) {
            ex.printStackTrace();
            writer = null;
        }
    }

    private void writeLine(String line) {
        if (writer == null) return;
        try {
            writer.write(line);
            writer.write('\n');
            writer.flush();
        } catch (IOException ex) {
            ex.printStackTrace();
        }
    }

    private void closeWriter() {
        if (writer == null) return;
        try {
            writer.close();
        } catch (IOException ignored) {
        }
        writer = null;
    }

    private void submit(Runnable r) {
        try {
            io.execute(r);
        } catch (RuntimeException ignored) {
            // executor уже остановлен — молча игнорируем
        }
    }
}
