package com.zoosool.state;

import com.zoosool.deriv.DerivTradingService;
import com.zoosool.enums.ChartChannel;
import com.zoosool.enums.StakeStepMode;
import com.zoosool.model.ActiveSymbol;
import com.zoosool.model.Balance;
import javafx.application.Platform;
import javafx.beans.property.*;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.collections.ObservableSet;

import java.util.EnumSet;
import java.util.List;

public class TradeWindowState {

    public static final String DEFAULT_STAKE = "0.35";

    private final BooleanProperty autoTradeEnabled = new SimpleBooleanProperty(false);
    private final BooleanProperty allowEquals = new SimpleBooleanProperty(false);
    private final ObservableSet<ChartChannel> enabledChannels = FXCollections.observableSet(EnumSet.noneOf(ChartChannel.class));
    private final ObjectProperty<ActiveSymbol> selectedAsset = new SimpleObjectProperty<>(null);
    private final StringProperty basis    = new SimpleStringProperty("stake");
    private final IntegerProperty duration = new SimpleIntegerProperty(2);
    private final StringProperty stake    = new SimpleStringProperty(DEFAULT_STAKE);
    private final ObjectProperty<StakeStepMode> stakeStepMode = new SimpleObjectProperty<>(StakeStepMode.MULTIPLIER);
    private final StringProperty multiplierCoefficient = new SimpleStringProperty("2.3");
    private final StringProperty adderCoefficient = new SimpleStringProperty("1");


    // NEW: направление для метронома, дефолт UP; переиспользуем сервисный enum
    private final ObjectProperty<DerivTradingService.Direction> direction =
            new SimpleObjectProperty<>(DerivTradingService.Direction.UP);

    // NEW: выбранная MA для отрисовки на графике, дефолт 16
    private final IntegerProperty selectedMaPeriod = new SimpleIntegerProperty(16);

    private final ObservableList<ActiveSymbol> symbols = FXCollections.observableArrayList();

    // symbols
    public ObservableList<ActiveSymbol> getSymbols() { return symbols; }
    public void setSymbols(List<ActiveSymbol> list) { symbols.setAll(list); }

    // autoTradeEnabled
    public BooleanProperty autoTradeEnabledProperty() { return autoTradeEnabled; }
    public boolean isAutoTradeEnabled() { return autoTradeEnabled.get(); }
    public void setAutoTradeEnabled(boolean v) { autoTradeEnabled.set(v); }


    // selectedAsset
    public ObjectProperty<ActiveSymbol> selectedAssetProperty() { return selectedAsset; }
    public ActiveSymbol getSelectedAsset() { return selectedAsset.get(); }
    public void setSelectedAsset(ActiveSymbol v) { selectedAsset.set(v); }

    // basis
    public StringProperty basisProperty() { return basis; }
    public String getBasis() { return basis.get(); }
    public void setBasis(String v) { basis.set(v); }

    // duration
    public IntegerProperty durationProperty() { return duration; }
    public int getDuration() { return duration.get(); }
    public void setDuration(int v) { duration.set(v); }

    // stake
    public StringProperty stakeProperty() { return stake; }
    public String getStake() { return stake.get(); }
    public void setStake(String v) { stake.set(v); }

    public ObjectProperty<StakeStepMode> stakeStepModeProperty() { return stakeStepMode; }
    public StakeStepMode getStakeStepMode() { return stakeStepMode.get(); }
    public void setStakeStepMode(StakeStepMode v) { stakeStepMode.set(v); }

    public StringProperty multiplierCoefficientProperty() { return multiplierCoefficient; }
    public String getMultiplierCoefficient() { return multiplierCoefficient.get(); }

    public StringProperty adderCoefficientProperty() { return adderCoefficient; }
    public String getAdderCoefficient() { return adderCoefficient.get(); }

    // call mode
    public BooleanProperty allowEqualsProperty() { return allowEquals; }
    public boolean isAllowEquals() { return allowEquals.get(); }
    public void setAllowEquals(boolean v) { allowEquals.set(v); }


    // NEW: direction
    public ObjectProperty<DerivTradingService.Direction> directionProperty() { return direction; }
    public DerivTradingService.Direction getDirection() { return direction.get(); }
    public void setDirection(DerivTradingService.Direction v) { direction.set(v); }

    // NEW: selectedMaPeriod
    public IntegerProperty selectedMaPeriodProperty() { return selectedMaPeriod; }
    public int getSelectedMaPeriod() { return selectedMaPeriod.get(); }
    public void setSelectedMaPeriod(int v) { selectedMaPeriod.set(v); }

    public ObservableSet<ChartChannel> enabledChannels() { return enabledChannels; }
    public boolean isChannelEnabled(ChartChannel c) { return enabledChannels.contains(c); }
    public void setChannelEnabled(ChartChannel c, boolean on) {
        if (on) enabledChannels.add(c);
        else enabledChannels.remove(c);
    }

    // balance: источник — поток сокета, поэтому мутация проперти маршалится в FX-поток здесь
    private final ObjectProperty<Balance> balance = new SimpleObjectProperty<>(null);

    public ObjectProperty<Balance> balanceProperty() { return balance; }
    public Balance getBalance() { return balance.get(); }
    public void setBalance(Balance v) {
        if (Platform.isFxApplicationThread()) {
            balance.set(v);
        } else {
            Platform.runLater(() -> balance.set(v));
        }
    }
}