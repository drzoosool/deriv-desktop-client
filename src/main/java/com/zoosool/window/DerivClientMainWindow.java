package com.zoosool.window;

import com.zoosool.deriv.ApiErrorConsole;
import com.zoosool.deriv.DerivTradingService;
import com.zoosool.enums.ChartChannel;
import com.zoosool.enums.StakeStepMode;
import com.zoosool.model.ActiveSymbol;
import com.zoosool.model.Balance;
import com.zoosool.model.PnlSummary;
import com.zoosool.model.DerivSession;
import com.zoosool.state.TradeWindowState;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.effect.DropShadow;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

import static javafx.collections.FXCollections.observableArrayList;

public class DerivClientMainWindow {

    private final AppLogView logView;
    private final TradeWindowState state;

    /*
     * Главный контейнер.
     *
     * Когда график скрыт:
     *
     *   [ rightColumn ]
     *
     * Когда открыт:
     *
     *   [ chart ][ rightColumn ]
     *
     * Никаких spacer'ов между контентом и краями окна нет.
     */
    private final HBox visualArea = new HBox(12);

    private final TextField stakeField = new TextField();

    private final ComboBox<ActiveSymbol> selectorCurrentAsset =
            new ComboBox<>();

    private final ComboBox<Integer> selectorDurationTicks =
            new ComboBox<>(
                    observableArrayList(
                            1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 15, 16, 17, 18, 19,
                            20, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32, 33, 34, 35, 43, 57, 61, 1000000)
            );

    private final ComboBox<String> selectorBasis =
            new ComboBox<>(observableArrayList("payout", "stake"));


    private final Button directionButton = new Button("UP");

    /*
     * График.
     */
    private final StackPane chartHolder = new StackPane();
    private final Button chartToggleButton = new Button("📈 Chart");

    private boolean chartVisible = false;

    /*
     * Ширина самого графика.
     *
     * Правая колонка не прибита к конкретной ширине:
     * JavaFX вычисляет необходимую ширину по форме.
     */
    private static final double CHART_WIDTH = 1000;



    public DerivClientMainWindow(
            DerivSession derivSession,
            AppLogView logView,
            TickChartView chartView,
            TradeWindowState state
    ) {
        this.logView = logView;
        this.state = state;

        /*
         * ─────────────────────────────────────────────────────────────
         * ROOT
         * ─────────────────────────────────────────────────────────────
         */

        visualArea.setPadding(new Insets(14));

        visualArea.addEventFilter(MouseEvent.MOUSE_PRESSED, e -> {
            if (!isInsideTextInput(e.getTarget())) {
                visualArea.requestFocus();
            }
        });
        visualArea.setFillHeight(true);
        visualArea.setAlignment(Pos.TOP_LEFT);

        visualArea.setStyle("""
                -fx-background-color: #0f172a;
                """);

        /*
         * ─────────────────────────────────────────────────────────────
         * HEADER
         * ─────────────────────────────────────────────────────────────
         */

        HBox header = new HBox(10);
        header.setAlignment(Pos.CENTER_LEFT);
        header.setPadding(new Insets(10, 12, 10, 12));

        header.setStyle("""
                -fx-background-color: rgba(255,255,255,0.06);
                -fx-background-radius: 14;
                -fx-border-radius: 14;
                -fx-border-color: rgba(255,255,255,0.10);
                """);

        Label title = new Label("Deriv Desktop Client");

        title.setStyle("""
                -fx-text-fill: white;
                -fx-font-size: 16px;
                -fx-font-weight: 700;
                """);

        Label badge = new Label("MVP");

        badge.setStyle("""
                -fx-text-fill: rgba(255,255,255,0.70);
                -fx-font-size: 12px;
                -fx-padding: 2 8 2 8;
                -fx-background-color: rgba(255,255,255,0.08);
                -fx-background-radius: 999;
                """);

        styleChartToggle(chartToggleButton);

        chartToggleButton.setOnAction(e -> toggleChart());

        Region headerSpacer = new Region();
        HBox.setHgrow(headerSpacer, Priority.ALWAYS);

        Label status = new Label(
                "Currency: " + safe(derivSession.currency())
        );

        status.setStyle("""
                -fx-text-fill: rgba(255,255,255,0.78);
                -fx-font-size: 12px;
                -fx-padding: 6 10 6 10;
                -fx-background-color: rgba(34,197,94,0.14);
                -fx-background-radius: 999;
                -fx-border-color: rgba(34,197,94,0.30);
                -fx-border-radius: 999;
                """);

        // ── MA selector (для графика) ─────────────────────────────────────
        Label maLabel = new Label("MA:");
        maLabel.setStyle("""
        -fx-text-fill: rgba(255,255,255,0.78);
        -fx-font-size: 12px;
        """);

        ComboBox<Integer> maSelector = new ComboBox<>(observableArrayList(16, 20, 50));
        maSelector.setValue(state.getSelectedMaPeriod());
        maSelector.setEditable(false);
        maSelector.setFocusTraversable(false);
        maSelector.setPrefHeight(28);
        styleComboBox(maSelector);
        applyDarkComboBoxCells(maSelector);

        maSelector.valueProperty().addListener((obs, oldV, newV) -> {
            if (newV == null) {
                maSelector.setValue(oldV != null ? oldV : 16);
            } else if (newV != state.getSelectedMaPeriod()) {
                state.setSelectedMaPeriod(newV);
            }
        });

        state.selectedMaPeriodProperty().addListener((obs, oldV, newV) -> {
            if (newV != null && newV.intValue() != (maSelector.getValue() == null ? -1 : maSelector.getValue())) {
                Platform.runLater(() -> maSelector.setValue(newV.intValue()));
            }
        });

        FlowPane channelBoxes = new FlowPane(14, 8);
        for (ChartChannel channel : ChartChannel.values()) {
            CheckBox cb = new CheckBox(channel.label());
            cb.setSelected(state.isChannelEnabled(channel));
            cb.setFocusTraversable(false);
            Region swatch = new Region();
            swatch.setMinSize(10, 10);
            swatch.setPrefSize(10, 10);
            swatch.setMaxSize(10, 10);
            swatch.setStyle("-fx-background-color: " + channel.color() + "; -fx-background-radius: 2;");
            cb.setGraphic(swatch);
            applyCheckBoxStyle(cb, cb.isSelected());
            cb.selectedProperty().addListener((obs, oldV, newV) -> {
                applyCheckBoxStyle(cb, newV);
                state.setChannelEnabled(channel, newV);
            });
            channelBoxes.getChildren().add(cb);
        }

        HBox maRow = new HBox(8, maLabel, maSelector);
        maRow.setAlignment(Pos.CENTER_LEFT);

        Label indicatorsTitle = new Label("Chart indicators");
        indicatorsTitle.setStyle("""
                -fx-text-fill: white;
                -fx-font-size: 13px;
                -fx-font-weight: 700;
                """);

        VBox indicatorsCard = new VBox(10, indicatorsTitle, maRow, channelBoxes);
        indicatorsCard.setPadding(new Insets(12));
        indicatorsCard.setStyle("""
                -fx-background-color: rgba(255,255,255,0.06);
                -fx-background-radius: 16;
                -fx-border-radius: 16;
                -fx-border-color: rgba(255,255,255,0.10);
                """);

        header.getChildren().addAll(title, badge, chartToggleButton, status);

        /*
         * ─────────────────────────────────────────────────────────────
         * TRADE CARD
         * ─────────────────────────────────────────────────────────────
         */

        VBox card = new VBox(12);

        card.setPadding(new Insets(12));

        card.setStyle("""
                -fx-background-color: rgba(255,255,255,0.06);
                -fx-background-radius: 16;
                -fx-border-radius: 16;
                -fx-border-color: rgba(255,255,255,0.10);
                """);

        card.setEffect(
                new DropShadow(
                        18,
                        Color.color(0, 0, 0, 0.35)
                )
        );

        Label cardTitle = new Label("Trade settings");

        cardTitle.setStyle("""
                -fx-text-fill: white;
                -fx-font-size: 13px;
                -fx-font-weight: 700;
                """);

        /*
         * ─────────────────────────────────────────────────────────────
         * FORM
         * ─────────────────────────────────────────────────────────────
         */

        GridPane form = new GridPane();

        form.setHgap(10);
        form.setVgap(10);

        ColumnConstraints labelColumn =
                new ColumnConstraints();

        labelColumn.setMinWidth(120);
        labelColumn.setHgrow(Priority.NEVER);

        ColumnConstraints inputColumn =
                new ColumnConstraints();

        inputColumn.setHgrow(Priority.ALWAYS);
        inputColumn.setFillWidth(true);

        form.getColumnConstraints().addAll(
                labelColumn,
                inputColumn
        );

        /*
         * Asset selector
         */

        List<ActiveSymbol> activeSymbols =
                derivSession.stepIndices();

        selectorCurrentAsset
                .getItems()
                .setAll(activeSymbols);

        selectorCurrentAsset.setEditable(false);

        selectorCurrentAsset.setCellFactory(cb ->
                new ListCell<>() {

                    @Override
                    protected void updateItem(
                            ActiveSymbol item,
                            boolean empty
                    ) {
                        super.updateItem(item, empty);

                        setText(
                                empty || item == null
                                        ? ""
                                        : item.displayName()
                        );

                        setStyle("""
                                -fx-text-fill: white;
                                -fx-background-color: #111827;
                                """);
                    }
                }
        );

        selectorCurrentAsset.setButtonCell(
                new ListCell<>() {

                    @Override
                    protected void updateItem(
                            ActiveSymbol item,
                            boolean empty
                    ) {
                        super.updateItem(item, empty);

                        setText(
                                empty || item == null
                                        ? ""
                                        : item.displayName()
                        );

                        setStyle("""
                                -fx-text-fill: white;
                                -fx-background-color: transparent;
                                """);
                    }
                }
        );

        selectorCurrentAsset
                .valueProperty()
                .addListener((obs, oldV, newV) -> {

                    if (newV == null) {

                        selectorCurrentAsset.setValue(
                                oldV != null
                                        ? oldV
                                        : (
                                        activeSymbols.isEmpty()
                                                ? null
                                                : activeSymbols.get(0)
                                )
                        );

                    } else if (
                            !newV.equals(
                                    state.getSelectedAsset()
                            )
                    ) {
                        state.setSelectedAsset(newV);
                    }
                });

        state.selectedAssetProperty()
                .addListener((obs, oldV, newV) -> {

                    if (newV == null) {
                        return;
                    }

                    if (!newV.equals(
                            selectorCurrentAsset.getValue()
                    )) {
                        Platform.runLater(
                                () -> selectorCurrentAsset
                                        .setValue(newV)
                        );
                    }

                });

        if (!activeSymbols.isEmpty()) {
            state.setSelectedAsset(
                    activeSymbols.get(0)
            );
        }

        /*
         * Basis selector
         */

        selectorBasis.setValue(state.getBasis());

        selectorBasis.setEditable(false);
        selectorBasis.setDisable(true);

        selectorBasis
                .valueProperty()
                .addListener((obs, oldV, newV) -> {

                    if (newV == null) {

                        selectorBasis.setValue(
                                oldV != null
                                        ? oldV
                                        : "stake"
                        );

                    } else if (
                            !newV.equals(state.getBasis())
                    ) {
                        state.setBasis(newV);
                    }
                });

        state.basisProperty()
                .addListener((obs, oldV, newV) -> {

                    if (
                            newV != null
                                    && !newV.equals(
                                    selectorBasis.getValue()
                            )
                    ) {
                        Platform.runLater(
                                () -> selectorBasis
                                        .setValue(newV)
                        );
                    }
                });

        /*
         * Duration
         */

        selectorDurationTicks
                .getSelectionModel()
                .selectFirst();

        selectorDurationTicks.setEditable(false);

        selectorDurationTicks
                .valueProperty()
                .addListener((obs, oldV, newV) -> {

                    if (newV == null) {

                        selectorDurationTicks.setValue(
                                oldV != null
                                        ? oldV
                                        : 2
                        );

                    } else if (
                            newV != state.getDuration()
                    ) {
                        state.setDuration(newV);
                    }
                });

        state.setDuration(selectorDurationTicks.getValue());

        state.durationProperty()
                .addListener((obs, oldV, newV) -> {

                    if (
                            newV != null
                                    && !newV.equals(
                                    selectorDurationTicks
                                            .getValue()
                            )
                    ) {
                        Platform.runLater(
                                () -> selectorDurationTicks
                                        .setValue(
                                                newV.intValue()
                                        )
                        );
                    }
                });

        /*
         * Stake
         */

        stakeField.setPromptText("Stake amount");
        stakeField.setText(state.getStake());
        stakeField.setPrefHeight(34);
        stakeField.setStyle(inputStyle());

        stakeField
                .textProperty()
                .addListener((obs, oldV, newV) -> {

                    if (!newV.equals(state.getStake())) {
                        state.setStake(newV);
                    }
                });

        stakeField.setTextFormatter(
                new TextFormatter<>(change -> {

                    String newText = change.getControlNewText();

                    if (newText == null || newText.matches("\\d*\\.?\\d*")) {
                        return change;
                    }

                    return null;
                })
        );

        state.stakeProperty()
                .addListener((obs, oldV, newV) -> {

                    if (
                            newV != null
                                    && !newV.equals(
                                    stakeField.getText()
                            )
                    ) {
                        Platform.runLater(
                                () -> stakeField
                                        .setText(newV)
                        );
                    }
                });

        /*
         * Styles
         */

        styleComboBox(selectorCurrentAsset);
        styleComboBox(selectorBasis);
        styleComboBox(selectorDurationTicks);

        applyDarkComboBoxCells(selectorBasis);
        applyDarkComboBoxCells(
                selectorDurationTicks
        );

        selectorCurrentAsset.setPrefHeight(34);
        selectorBasis.setPrefHeight(34);
        selectorDurationTicks.setPrefHeight(34);

        selectorCurrentAsset.setMaxWidth(
                Double.MAX_VALUE
        );

        selectorBasis.setMaxWidth(
                Double.MAX_VALUE
        );

        selectorDurationTicks.setMaxWidth(
                Double.MAX_VALUE
        );

        form.add(
                fieldLabel("Current asset"),
                0,
                0
        );

        form.add(
                selectorCurrentAsset,
                1,
                0
        );

        form.add(
                fieldLabel("Pay mode"),
                0,
                1
        );

        form.add(
                selectorBasis,
                1,
                1
        );

        form.add(
                fieldLabel("Duration"),
                0,
                2
        );

        form.add(
                selectorDurationTicks,
                1,
                2
        );

        form.add(
                fieldLabel("Stake"),
                0,
                3
        );

        form.add(
                stakeField,
                1,
                3
        );

        /*
         * ─────────────────────────────────────────────────────────────
         * CHECKBOXES
         * ─────────────────────────────────────────────────────────────
         */

        CheckBox autoTradeCheckBox =
                new CheckBox("Enable auto-trade");

        autoTradeCheckBox.setSelected(
                state.isAutoTradeEnabled()
        );

        autoTradeCheckBox
                .selectedProperty()
                .addListener((obs, oldV, newV) -> {

                    applyCheckBoxStyle(
                            autoTradeCheckBox,
                            newV
                    );

                    if (
                            newV !=
                                    state.isAutoTradeEnabled()
                    ) {
                        state.setAutoTradeEnabled(newV);
                    }
                });

        state.autoTradeEnabledProperty()
                .addListener((obs, oldV, newV) -> {

                    if (
                            newV !=
                                    autoTradeCheckBox
                                            .isSelected()
                    ) {
                        Platform.runLater(() -> {

                            autoTradeCheckBox
                                    .setSelected(newV);

                            applyCheckBoxStyle(
                                    autoTradeCheckBox,
                                    newV
                            );
                        });
                    }

                    logView.log(
                            "Auto-trade: "
                                    + (
                                    newV
                                            ? "ENABLED ✅"
                                            : "DISABLED ⛔"
                            )
                    );
                });

        applyCheckBoxStyle(
                autoTradeCheckBox,
                autoTradeCheckBox.isSelected()
        );

        /*
         * Allow equals
         */

        CheckBox allowEqualsCheckBox =
                new CheckBox("Allow equals");

        allowEqualsCheckBox.setSelected(
                state.isAllowEquals()
        );

        allowEqualsCheckBox
                .selectedProperty()
                .addListener((obs, oldV, newV) -> {

                    applyCheckBoxStyle(
                            allowEqualsCheckBox,
                            newV
                    );

                    if (
                            newV !=
                                    state.isAllowEquals()
                    ) {
                        state.setAllowEquals(newV);
                    }
                });

        state.allowEqualsProperty()
                .addListener((obs, oldV, newV) -> {

                    if (
                            newV !=
                                    allowEqualsCheckBox
                                            .isSelected()
                    ) {
                        Platform.runLater(() -> {

                            allowEqualsCheckBox
                                    .setSelected(newV);

                            applyCheckBoxStyle(
                                    allowEqualsCheckBox,
                                    newV
                            );
                        });
                    }
                });

        applyCheckBoxStyle(
                allowEqualsCheckBox,
                allowEqualsCheckBox.isSelected()
        );

        CheckBox journalCheckBox = new CheckBox("Trade journal");
        journalCheckBox.setSelected(state.isJournalEnabled());
        journalCheckBox.setFocusTraversable(false);
        journalCheckBox.selectedProperty().addListener((obs, oldV, newV) -> {
            applyCheckBoxStyle(journalCheckBox, newV);
            if (newV != state.isJournalEnabled()) {
                state.setJournalEnabled(newV);
                logView.log("Trade journal: " + (newV ? "ON" : "OFF"));
            }
        });
        applyCheckBoxStyle(journalCheckBox, journalCheckBox.isSelected());

        HBox checkBoxes = new HBox(
                16,
                autoTradeCheckBox,
                allowEqualsCheckBox,
                journalCheckBox
        );

        checkBoxes.setAlignment(Pos.CENTER_LEFT);

        /*
         * Strategy
         */

        applyDirectionButtonStyle(
                directionButton,
                state.getDirection()
        );

        directionButton.setPrefHeight(56);
        directionButton.setMinHeight(56);
        directionButton.setMaxWidth(Double.MAX_VALUE);

        directionButton.setOnAction(e -> {

            DerivTradingService.Direction current =
                    state.getDirection();

            DerivTradingService.Direction next =
                    current ==
                            DerivTradingService.Direction.UP
                            ? DerivTradingService.Direction.DOWN
                            : DerivTradingService.Direction.UP;

            state.setDirection(next);
        });

        state.directionProperty()
                .addListener((obs, oldV, newV) -> {

                    if (newV == null) {
                        return;
                    }

                    Platform.runLater(
                            () -> applyDirectionButtonStyle(
                                    directionButton,
                                    newV
                            )
                    );
                });

        Label modeLabel =
                new Label("Step:");

        modeLabel.setStyle("""
                -fx-text-fill: rgba(255,255,255,0.78);
                -fx-font-size: 12px;
                """);

        ToggleGroup stepGroup = new ToggleGroup();

        RadioButton multiplierRadio = new RadioButton("← × Multiplier");
        RadioButton adderRadio = new RadioButton("→ + Adder");

        multiplierRadio.setToggleGroup(stepGroup);
        adderRadio.setToggleGroup(stepGroup);
        multiplierRadio.setUserData(StakeStepMode.MULTIPLIER);
        adderRadio.setUserData(StakeStepMode.ADDER);
        multiplierRadio.setFocusTraversable(false);
        adderRadio.setFocusTraversable(false);

        applyRadioStyle(multiplierRadio);
        applyRadioStyle(adderRadio);

        if (state.getStakeStepMode() == StakeStepMode.ADDER) {
            adderRadio.setSelected(true);
        } else {
            multiplierRadio.setSelected(true);
        }

        stepGroup.selectedToggleProperty()
                .addListener((obs, oldT, newT) -> {
                    if (newT == null) {
                        oldT.setSelected(true);
                        return;
                    }
                    state.setStakeStepMode((StakeStepMode) newT.getUserData());
                });

        state.stakeStepModeProperty()
                .addListener((obs, oldV, newV) -> {
                    if (newV == null) {
                        return;
                    }
                    RadioButton target =
                            newV == StakeStepMode.ADDER ? adderRadio : multiplierRadio;
                    if (!target.isSelected()) {
                        target.setSelected(true);
                    }
                });

        TextField multiplierField =
                coefficientField(state.multiplierCoefficientProperty());
        TextField adderField =
                coefficientField(state.adderCoefficientProperty());

        HBox strategyRow = new HBox(
                8,
                modeLabel,
                multiplierRadio,
                multiplierField,
                adderRadio,
                adderField
        );

        strategyRow.setAlignment(
                Pos.CENTER_LEFT
        );

        VBox buttonsBox = new VBox(
                8,
                checkBoxes,
                strategyRow
        );

        /*
         * Card contents
         */

        card.getChildren()
                .addAll(
                        cardTitle,
                        form,
                        buttonsBox
                );

        /*
         * ─────────────────────────────────────────────────────────────
         * BALANCE
         * ─────────────────────────────────────────────────────────────
         *
         * Значение течёт: socket → BalanceHandler → state.balanceProperty().
         * Мутация проперти маршалится в FX-поток в state.setBalance,
         * поэтому здесь достаточно binding без ручного runLater.
         */
        Label balanceCaption = new Label("Balance");
        balanceCaption.setStyle("""
        -fx-text-fill: rgba(255,255,255,0.55);
        -fx-font-size: 11px;
        -fx-font-weight: 700;
        """);

        Label balanceValue = new Label();
        balanceValue.setStyle("""
        -fx-text-fill: #22c55e;
        -fx-font-size: 20px;
        -fx-font-weight: 800;
        """);

        balanceValue.textProperty().bind(
                Bindings.createStringBinding(
                        () -> formatBalance(state.getBalance()),
                        state.balanceProperty()
                )
        );

        Label sessionPnlValue = new Label();
        sessionPnlValue.setStyle("-fx-font-size: 13px; -fx-font-weight: 700;");
        Label totalPnlValue = new Label();
        totalPnlValue.setStyle("-fx-font-size: 13px; -fx-font-weight: 700;");

        Label recoverValue = new Label();
        recoverValue.setStyle("-fx-font-size: 13px; -fx-font-weight: 700;");

        Runnable refreshPnl = () -> {
            PnlSummary p = state.getPnl();
            sessionPnlValue.setText(formatSessionPnl(p));
            sessionPnlValue.setTextFill(pnlColor(p == null ? null : p.sessionProfit()));
            totalPnlValue.setText(formatTotalPnl(p));
            totalPnlValue.setTextFill(pnlColor(p == null ? null : p.totalProfit()));
            recoverValue.setText(formatRecover(p));
            recoverValue.setTextFill(recoverColor(p == null ? null : p.fromAnchor()));
        };
        state.pnlProperty().addListener((obs, oldV, newV) -> refreshPnl.run());
        refreshPnl.run();

        VBox balancePanel = new VBox(2, balanceCaption, balanceValue, sessionPnlValue, totalPnlValue, recoverValue);
        balancePanel.setPadding(new Insets(10, 14, 10, 14));
        balancePanel.setFillWidth(true);
        balancePanel.setStyle("""
        -fx-background-color: rgba(34,197,94,0.10);
        -fx-background-radius: 14;
        -fx-border-radius: 14;
        -fx-border-color: rgba(34,197,94,0.25);
        """);

        /*
         * ─────────────────────────────────────────────────────────────
         * RIGHT COLUMN
         * ─────────────────────────────────────────────────────────────
         *
         * ВАЖНО:
         *
         * здесь нет жёсткого maxWidth.
         *
         * Колонка получает ширину, необходимую её содержимому.
         * Поэтому окно после sizeToScene() будет ровно по форме.
         */

        VBox rightColumn = new VBox(10);

        rightColumn.getChildren()
                .addAll(
                        header,
                        balancePanel,
                        card,
                        directionButton,
                        indicatorsCard
                );

        rightColumn.setFillWidth(true);

        /*
         * Небольшая нижняя граница нужна только для того,
         * чтобы интерфейс не мог схлопнуться совсем.
         *
         * Реальная ширина определяется содержимым.
         */
        rightColumn.setMinWidth(500);

        HBox.setHgrow(
                rightColumn,
                Priority.NEVER
        );

        /*
         * ─────────────────────────────────────────────────────────────
         * CHART
         * ─────────────────────────────────────────────────────────────
         */

        Node chartNode =
                chartView.getNode();

        chartHolder.getChildren()
                .add(chartNode);

        chartHolder.setStyle("""
                -fx-background-color: rgba(255,255,255,0.04);
                -fx-background-radius: 16;
                """);

        /*
         * Стартуем БЕЗ графика.
         *
         * managed=false — ключевая вещь.
         * JavaFX полностью игнорирует chartHolder
         * при расчёте размера HBox.
         */
        hideChart();

        HBox.setHgrow(
                chartHolder,
                Priority.ALWAYS
        );

        /*
         * НИКАКОГО hSpacer здесь больше нет.
         */
        visualArea.getChildren()
                .addAll(
                        chartHolder,
                        rightColumn
                );

        /*
         * ─────────────────────────────────────────────────────────────
         * INITIAL WINDOW SIZE
         * ─────────────────────────────────────────────────────────────
         *
         * Как только visualArea попадёт в Scene/Stage,
         * автоматически подгоняем Stage под фактический контент.
         *
         * Поэтому внешний код больше не обязан заранее знать,
         * какой ширины должно быть окно.
         */

        /*
         * ─────────────────────────────────────────────────────────────
         * FOCUS
         * ─────────────────────────────────────────────────────────────
         */

        directionButton.setFocusTraversable(false);

        autoTradeCheckBox.setFocusTraversable(false);
        allowEqualsCheckBox.setFocusTraversable(false);


        selectorCurrentAsset.setFocusTraversable(false);
        selectorBasis.setFocusTraversable(false);
        selectorDurationTicks.setFocusTraversable(false);

        visualArea.sceneProperty().addListener((obsScene, oldScene, newScene) -> {
            if (newScene == null) return;
            newScene.windowProperty().addListener((obsWin, oldWin, newWin) -> {
                if (newWin instanceof Stage st) {
                    installFullscreenChartGuard(st);
                }
            });
        });
    }

    /*
     * ─────────────────────────────────────────────────────────────
     * Полноэкранный режим только с открытым графиком:
     *  - развернуть в полный экран без открытого графика нельзя
     *    (разворот тут же откатывается);
     *  - пока в полном экране — кнопка графика заблокирована,
     *    закрыть график нельзя;
     *  - выход из полного экрана сам закрывает график.
     * ─────────────────────────────────────────────────────────────
     */
    private void installFullscreenChartGuard(Stage stage) {
        stage.maximizedProperty().addListener((obs, wasMax, isMax) ->
                onFullscreenLikeChanged(stage, isMax));
        stage.fullScreenProperty().addListener((obs, wasFs, isFs) ->
                onFullscreenLikeChanged(stage, isFs));
    }

    private void onFullscreenLikeChanged(Stage stage, boolean entering) {
        if (entering) {
            if (!chartVisible) {
                Platform.runLater(() -> {
                    stage.setMaximized(false);
                    stage.setFullScreen(false);
                });
                return;
            }
            chartToggleButton.setDisable(true);
        } else {
            chartToggleButton.setDisable(false);

            if (chartVisible) {
                chartVisible = false;
                hideChart();
                chartToggleButton.setText("📈 Chart");
                visualArea.requestLayout();
                Platform.runLater(this::fitStageToContentKeepingRightEdge);
            }
        }
    }


    public Parent getVisualArea() {
        return visualArea;
    }

    public void releaseTextFocus() {
        visualArea.requestFocus();
    }

    private static int assetShiftFor(KeyEvent e) {
        String text = e.getText() == null ? "" : e.getText().toLowerCase();

        if (e.getCode() == KeyCode.CLOSE_BRACKET || text.equals("ъ")) {
            return -1;
        }

        if (e.getCode() == KeyCode.BACK_SLASH || text.equals("ё")) {
            return 1;
        }

        return 0;
    }

    private void shiftCurrentAsset(int delta) {
        List<ActiveSymbol> items = selectorCurrentAsset.getItems();
        if (items.isEmpty()) {
            return;
        }

        int current = items.indexOf(selectorCurrentAsset.getValue());
        int next = current < 0
                ? 0
                : Math.floorMod(current + delta, items.size());

        selectorCurrentAsset.setValue(items.get(next));
    }

    private boolean isTextInputFocused() {
        Scene scene = visualArea.getScene();
        return scene != null && scene.getFocusOwner() instanceof TextInputControl;
    }

    private static boolean isInsideTextInput(Object target) {
        Node node = target instanceof Node n ? n : null;
        while (node != null) {
            if (node instanceof TextInputControl) {
                return true;
            }
            node = node.getParent();
        }
        return false;
    }


    /*
     * ═════════════════════════════════════════════════════════════════
     * CHART
     * ═════════════════════════════════════════════════════════════════
     */

    private void toggleChart() {

        chartVisible = !chartVisible;

        if (chartVisible) {
            showChart();

            chartToggleButton.setText(
                    "📈 Chart ◀"
            );
        } else {
            hideChart();

            chartToggleButton.setText(
                    "📈 Chart"
            );
        }

        /*
         * Layout должен сначала увидеть новое managed/visible состояние.
         */
        visualArea.requestLayout();

        /*
         * После layout пересчитываем Stage.
         */
        Platform.runLater(
                this::fitStageToContentKeepingRightEdge
        );
    }


    private void showChart() {

        chartHolder.setMinWidth(CHART_WIDTH);
        chartHolder.setPrefWidth(CHART_WIDTH);
        chartHolder.setMaxWidth(Double.MAX_VALUE);

        /*
         * Сначала managed, затем visible.
         */
        chartHolder.setManaged(true);
        chartHolder.setVisible(true);
    }


    private void hideChart() {

        /*
         * Скрываем и полностью исключаем из layout.
         */
        chartHolder.setVisible(false);
        chartHolder.setManaged(false);

        chartHolder.setMinWidth(0);
        chartHolder.setPrefWidth(0);
        chartHolder.setMaxWidth(0);
    }


    /*
     * Подгоняет размер окна к текущему содержимому,
     * сохраняя положение ПРАВОГО края.
     *
     * Было:
     *
     *             ┌──── form ────┐
     *             │              │
     *             └──────────────┘
     *
     * Chart ON:
     *
     * ┌──── chart ────┬──── form ────┐
     * │               │              │
     * └───────────────┴──────────────┘
     *
     * Правая граница остаётся там же.
     */
    private void fitStageToContentKeepingRightEdge() {

        Stage stage = getStage();

        if (stage == null) {
            return;
        }

        double oldRightEdge =
                stage.getX()
                        + stage.getWidth();

        /*
         * CSS + layout перед определением pref size.
         */
        Scene scene = visualArea.getScene();

        if (scene != null) {
            scene.getRoot().applyCss();
            scene.getRoot().layout();
        }

        /*
         * JavaFX сам вычисляет размер Stage
         * по текущему managed-контенту.
         */
        stage.sizeToScene();

        /*
         * Возвращаем правую границу на прежнее место.
         */
        double newX =
                oldRightEdge
                        - stage.getWidth();

        /*
         * Простая защита от ухода окна
         * за левую границу экрана.
         */
        stage.setX(
                Math.max(0, newX)
        );
    }

    private Stage getStage() {

        Scene scene =
                visualArea.getScene();

        if (scene == null) {
            return null;
        }

        Window window =
                scene.getWindow();

        if (window instanceof Stage stage) {
            return stage;
        }

        return null;
    }


    /*
     * ═════════════════════════════════════════════════════════════════
     * HOTKEYS
     * ═════════════════════════════════════════════════════════════════
     */

    private static int stakeShiftFor(KeyEvent e) {
        String text = e.getText() == null ? "" : e.getText().toLowerCase();

        if (e.isShiftDown()) {
            return 0;
        }

        if (e.getCode() == KeyCode.OPEN_BRACKET || text.equals("[") || text.equals("х")) {
            return 1;
        }

        if (e.getCode() == KeyCode.QUOTE || text.equals("'") || text.equals("э")) {
            return -1;
        }

        return 0;
    }

    public void handleHotkey(KeyEvent e) {

        int stakeShift = stakeShiftFor(e);

        if (stakeShift != 0) {

            if (isTextInputFocused()) {
                return;
            }

            stepStake(stakeShift > 0);

            e.consume();
            return;
        }

        int assetShift = assetShiftFor(e);

        if (assetShift != 0) {

            if (isTextInputFocused()) {
                return;
            }

            shiftCurrentAsset(assetShift);

            e.consume();
            return;
        }

        switch (e.getCode()) {

            case UP, PAGE_UP -> {

                state.setDirection(
                        DerivTradingService.Direction.UP
                );

                logView.log(
                        "Direction: UP (key)"
                );

                stepStakeOnArrow();

                e.consume();
            }

            case DOWN, PAGE_DOWN -> {

                state.setDirection(
                        DerivTradingService.Direction.DOWN
                );

                logView.log(
                        "Direction: DOWN (key)"
                );

                stepStakeOnArrow();

                e.consume();
            }

            case ESCAPE -> {

                if (stakeField.isFocused()) {
                    releaseTextFocus();
                    e.consume();
                }
            }

            case LEFT -> {

                if (isTextInputFocused()) {
                    return;
                }

                state.setStakeStepMode(StakeStepMode.MULTIPLIER);

                e.consume();
            }

            case RIGHT -> {

                if (isTextInputFocused()) {
                    return;
                }

                state.setStakeStepMode(StakeStepMode.ADDER);

                e.consume();
            }

            case SHIFT -> {

                if (stakeField.isFocused()) {
                    releaseTextFocus();
                } else if (isTextInputFocused()) {
                    return;
                }

                state.setStake(TradeWindowState.DEFAULT_STAKE);

                logView.log("Stake reset to " + TradeWindowState.DEFAULT_STAKE + " (key)");

                e.consume();
            }

            case SPACE -> {

                boolean next =
                        !state.isAutoTradeEnabled();

                state.setAutoTradeEnabled(next);

                logView.log(
                        "Auto-trade toggled by key: "
                                + (
                                next
                                        ? "ON"
                                        : "OFF"
                        )
                );

                e.consume();
            }

            default -> {
            }
        }
    }

    private void stepStakeOnArrow() {

        if (!state.isAutoTradeEnabled()) {
            return;
        }

        stepStake(true);
    }

    private void stepStake(boolean up) {

        BigDecimal currentStake = parseStakeOrLog();

        if (currentStake == null) {
            return;
        }

        StakeStepMode mode = state.getStakeStepMode();
        boolean adder = mode == StakeStepMode.ADDER;

        String rawCoefficient = adder
                ? state.getAdderCoefficient()
                : state.getMultiplierCoefficient();

        BigDecimal coefficient = parseCoefficient(rawCoefficient);

        if (coefficient == null) {
            ApiErrorConsole.error(
                    "stake step skipped: invalid " + mode + " coefficient '" + rawCoefficient + "'"
            );
            return;
        }

        BigDecimal nextStake;

        if (up) {
            nextStake = (adder
                    ? currentStake.add(coefficient)
                    : currentStake.multiply(coefficient))
                    .setScale(2, RoundingMode.CEILING);
        } else {
            BigDecimal min = new BigDecimal(TradeWindowState.DEFAULT_STAKE);
            nextStake = (adder
                    ? currentStake.subtract(coefficient)
                    : currentStake.divide(coefficient, 2, RoundingMode.FLOOR))
                    .setScale(2, RoundingMode.FLOOR)
                    .max(min);
        }

        state.setStake(nextStake.toPlainString());

        logView.log(
                "Stake " + (up ? (adder ? "+" : "x") : (adder ? "-" : "/")) + coefficient.toPlainString()
                        + ": " + currentStake.toPlainString()
                        + " -> " + nextStake.toPlainString()
        );
    }

    private static BigDecimal parseCoefficient(String raw) {

        if (raw == null || raw.isBlank()) {
            return null;
        }

        try {
            BigDecimal v = new BigDecimal(raw.trim().replace(',', '.'));
            return v.signum() > 0 ? v : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private TextField coefficientField(javafx.beans.property.StringProperty property) {

        TextField field = new TextField(property.get());

        field.setPrefWidth(64);
        field.setPrefHeight(34);
        field.setStyle(inputStyle());

        field.setTextFormatter(
                new TextFormatter<>(change ->
                        change.getControlNewText().matches("\\d*([.,]\\d*)?")
                                ? change
                                : null
                )
        );

        field.textProperty().bindBidirectional(property);

        return field;
    }

    private static void applyRadioStyle(
            RadioButton radioButton
    ) {

        radioButton.setStyle("""
                -fx-text-fill: rgba(255,255,255,0.85);
                -fx-font-size: 12px;
                -fx-mark-color: black;
                """);
    }


    /*
     * ═════════════════════════════════════════════════════════════════
     * CONTRACT
     * ═════════════════════════════════════════════════════════════════
     */

    private BigDecimal parseStakeOrLog() {

        String raw =
                state.getStake();

        if (
                raw == null
                        || raw.isBlank()
        ) {
            logView.log(
                    "Stake is empty"
            );

            return null;
        }

        try {

            BigDecimal stake =
                    new BigDecimal(
                            raw.trim()
                    );

            if (stake.signum() <= 0) {

                logView.log(
                        "Stake must be > 0"
                );

                return null;
            }

            return stake;

        } catch (NumberFormatException ex) {

            logView.log(
                    "Invalid stake: " + raw
            );

            return null;
        }
    }


    /*
     * ═════════════════════════════════════════════════════════════════
     * STYLES
     * ═════════════════════════════════════════════════════════════════
     */

    private void styleChartToggle(Button button) {

        button.setFocusTraversable(false);

        button.setStyle("""
                -fx-background-color: rgba(255,255,255,0.10);
                -fx-text-fill: white;
                -fx-font-size: 12px;
                -fx-font-weight: 700;
                -fx-background-radius: 999;
                -fx-padding: 4 12 4 12;
                -fx-cursor: hand;
                """);
    }


    private static void applyCheckBoxStyle(
            CheckBox checkBox,
            boolean selected
    ) {

        checkBox.setStyle(
                selected
                        ? """
                        -fx-text-fill: rgba(255,255,255,0.85);
                        -fx-font-size: 12px;
                        -fx-mark-color: black;
                        -fx-background-color: white, white, #22c55e;
                        """
                        : """
                        -fx-text-fill: rgba(255,255,255,0.85);
                        -fx-font-size: 12px;
                        -fx-mark-color: black;
                        -fx-background-color: rgba(255,255,255,0.15), rgba(255,255,255,0.15), #1e293b;
                        """
        );
    }


    private static void applyDirectionButtonStyle(
            Button button,
            DerivTradingService.Direction direction
    ) {

        boolean up =
                direction ==
                        DerivTradingService.Direction.UP;

        button.setText(
                up
                        ? "▲ UP"
                        : "▼ DOWN"
        );

        button.setStyle("""
                -fx-background-color: %s;
                -fx-text-fill: white;
                -fx-font-weight: 800;
                -fx-font-size: 20px;
                -fx-background-radius: 14;
                -fx-padding: 10 14 10 14;
                -fx-cursor: hand;
                -fx-effect: dropshadow(gaussian, %s, 16, 0.2, 0, 4);
                """.formatted(
                up
                        ? "#22c55e"
                        : "#ef4444",
                up
                        ? "rgba(34,197,94,0.45)"
                        : "rgba(239,68,68,0.45)"
        ));
    }


    private void styleComboBox(
            ComboBox<?> comboBox
    ) {

        comboBox.setStyle("""
                -fx-background-color: rgba(255,255,255,0.08);
                -fx-background-radius: 10;
                -fx-border-radius: 10;
                -fx-border-color: rgba(255,255,255,0.12);
                -fx-padding: 2 8 2 8;
                """);
    }


    private static <T> void applyDarkComboBoxCells(
            ComboBox<T> comboBox
    ) {

        comboBox.setCellFactory(
                listView ->
                        new ListCell<>() {

                            @Override
                            protected void updateItem(
                                    T item,
                                    boolean empty
                            ) {
                                super.updateItem(
                                        item,
                                        empty
                                );

                                setText(
                                        empty || item == null
                                                ? ""
                                                : item.toString()
                                );

                                setStyle("""
                                        -fx-text-fill: white;
                                        -fx-background-color: #111827;
                                        """);
                            }
                        }
        );

        comboBox.setButtonCell(
                new ListCell<>() {

                    @Override
                    protected void updateItem(
                            T item,
                            boolean empty
                    ) {
                        super.updateItem(
                                item,
                                empty
                        );

                        setText(
                                empty || item == null
                                        ? ""
                                        : item.toString()
                        );

                        setStyle("""
                                -fx-text-fill: white;
                                -fx-background-color: transparent;
                                """);
                    }
                }
        );
    }


    private String inputStyle() {

        return """
                -fx-background-color: rgba(255,255,255,0.08);
                -fx-background-radius: 10;
                -fx-border-radius: 10;
                -fx-border-color: rgba(255,255,255,0.12);
                -fx-padding: 8 10 8 10;
                -fx-text-fill: white;
                -fx-prompt-text-fill: rgba(255,255,255,0.45);
                """;
    }


    private Label fieldLabel(
            String text
    ) {

        Label label =
                new Label(text + ":");

        label.setStyle("""
                -fx-text-fill: rgba(255,255,255,0.78);
                -fx-font-size: 12px;
                """);

        return label;
    }


    private String safe(String value) {

        return (
                value == null
                        || value.isBlank()
        )
                ? "N/A"
                : value;
    }

    private static String formatSessionPnl(PnlSummary p) {
        if (p == null || p.sessionId() == 0) return "Session: —";
        return "Session #" + p.sessionId() + " " + (p.sessionRunning() ? "▶" : "■")
                + "  " + signed(p.sessionProfit())
                + "   trades " + p.sessionTrades();
    }

    private static String formatTotalPnl(PnlSummary p) {
        if (p == null) return "Total —";
        return "Total " + signed(p.totalProfit()) + "   trades " + p.totalTrades();
    }

    private static String formatRecover(PnlSummary p) {
        String from = (p == null || p.anchorSessionId() == 0) ? "" : " #" + p.anchorSessionId();
        BigDecimal v = p == null ? null : p.fromAnchor();
        if (v == null) return "Peak" + from + ": —";
        return "From peak" + from + ": " + signed(v);
    }

    private static javafx.scene.paint.Color recoverColor(BigDecimal v) {
        if (v == null) return javafx.scene.paint.Color.rgb(255, 255, 255, 0.7);
        return v.signum() >= 0 ? javafx.scene.paint.Color.web("#22c55e") : javafx.scene.paint.Color.web("#ef4444");
    }

    private static String signed(BigDecimal v) {
        if (v == null) return "—";
        BigDecimal r = v.setScale(2, RoundingMode.HALF_UP);
        return (r.signum() > 0 ? "+" : "") + r.toPlainString();
    }

    private static javafx.scene.paint.Color pnlColor(BigDecimal v) {
        if (v == null || v.signum() == 0) return javafx.scene.paint.Color.rgb(255, 255, 255, 0.7);
        return v.signum() > 0 ? javafx.scene.paint.Color.web("#22c55e") : javafx.scene.paint.Color.web("#ef4444");
    }

    private static String formatBalance(Balance b) {
        if (b == null) {
            return "—";
        }

        // Deriv отдаёт баланс уже с точностью валюты счёта.
        // BigDecimal + stripTrailingZeros корректно покрывает и фиат (2 знака),
        // и крипто (BTC/ETH и т.п. с длинной дробной частью) без таблицы валют.
        BigDecimal amt = BigDecimal.valueOf(b.amount())
                .setScale(8, RoundingMode.HALF_UP)
                .stripTrailingZeros();

        if (amt.scale() < 2) {
            amt = amt.setScale(2, RoundingMode.HALF_UP);
        }

        String num = amt.toPlainString();
        String cur = (b.currency() == null || b.currency().isBlank())
                ? ""
                : " " + b.currency();

        return num + cur;
    }
}
