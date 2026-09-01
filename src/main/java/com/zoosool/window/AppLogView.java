package com.zoosool.window;

import com.zoosool.logger.AsyncFileLogger;
import javafx.application.Platform;
import javafx.scene.Parent;
import javafx.scene.control.TextArea;
import javafx.scene.layout.VBox;

import java.nio.file.Path;
import java.util.function.Consumer;

public class AppLogView {

    private final TextArea area = new TextArea();
    private final AsyncFileLogger fileLogger = new AsyncFileLogger(Path.of("diag-logs"), "app");

    public AppLogView() {
        area.setEditable(false);
        area.setWrapText(true);
        area.setPrefRowCount(8);
    }

    public Parent getNode() {
        return new VBox(area);
    }

    public void log(String msg) {
        fileLogger.log(msg);
//        if (Platform.isFxApplicationThread()) {
//            area.appendText(msg + "\n");
//        } else {
//            Platform.runLater(() -> area.appendText(msg + "\n"));
//        }
    }

    public Consumer<String> logger() {
        return this::log;
    }

    public void close() {
        fileLogger.close();
    }

    public void clear() {
        if (Platform.isFxApplicationThread()) {
            area.clear();
        } else {
            Platform.runLater(area::clear);
        }
    }
}
