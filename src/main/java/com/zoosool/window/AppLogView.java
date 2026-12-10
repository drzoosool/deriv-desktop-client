package com.zoosool.window;

import com.zoosool.logger.AsyncFileLogger;

import java.nio.file.Path;
import java.util.function.Consumer;

public class AppLogView {

    private final AsyncFileLogger fileLogger = new AsyncFileLogger(Path.of("diag-logs"), "app");

    public void log(String msg) {
        fileLogger.log(msg);
    }

    public Consumer<String> logger() {
        return this::log;
    }

    public void close() {
        fileLogger.close();
    }
}
