# CLAUDE.md

Этот файл — контекст для Claude Code при работе в этом репозитории.

## RULES

**Торговля и любой запуск приложения — только против demo-аккаунта Deriv. Live-токен не использовать. Приложение (`java -jar`, `mvn exec:java`, `mvn javafx:run` и т. п.) не запускать без явного разрешения владельца репозитория.**

Это не формальность: `DerivWebSocketClientFactory` действительно выбирает demo-аккаунт по полю `account_type` и проверяет, что WS URL содержит `/ws/demo` (см. раздел «WS-слой» ниже) — но два вспомогательных класса (`DerivExportHistory`, `DerivTickTest`) обходят этот механизм и работают с REST/WS напрямую по захардкоженному PAT. Не запускать их не глядя.

---

## Стек

- **Язык:** Java 17 (`maven.compiler.source/target=17`).
- **UI:** JavaFX 17.0.10 (`javafx-controls`, `javafx-graphics`), classifier `mac-aarch64` активируется профилем Maven только на macOS/aarch64 — на другой ОС/архитектуре сборка потребует правки `pom.xml` (добавить свой профиль/classifier).
- **WebSocket-клиент:** `org.java-websocket:Java-WebSocket:1.6.0`.
- **JSON:** Jackson (`jackson-databind:2.20.1`).
- **Тесты:** JUnit 5 (`junit-jupiter:5.11.4`) через `maven-surefire-plugin`, но **`src/test/java` фактически пуст** (есть только пустые пакеты `com/zoosool/analyze`, реальных тестов нет).
- **Сборка:** Maven, плагин `org.openjfx:javafx-maven-plugin:0.0.8`.
- **Main-класс:** `com.zoosool.DerivDesktopClientApp` (задан в конфигурации `javafx-maven-plugin`, `extends javafx.application.Application`).

## Команды сборки и тестов

```bash
mvn compile              # компиляция
mvn test                 # прогонит surefire, но реальных тестов нет — фактически no-op
mvn package              # сборка (без fat-jar плагина — обычный jar без зависимостей в MANIFEST)
```

Запуск приложения (JavaFX-плагин, exec-профиль `run`/`debug` с удалённым дебагером на порту 5005) **не выполнять без явного разрешения** — см. RULES. Если разрешение получено, команда такая:

```bash
mvn javafx:run            # execution id "run", main = com.zoosool.DerivDesktopClientApp
mvn javafx:run@debug      # execution id "debug", suspend-attach на *:5005
```

Приложению для старта нужен файл `config.deriv.properties` в рабочей директории (см. «Конфигурация» ниже) — без него `DerivAppConfig.load()` бросит `IllegalStateException`.

## Конфигурация

`config.deriv.properties` (в `.gitignore`, не коммитится) содержит:

```
deriv.app.token=...       # обязателен — Deriv API token (PAT)
deriv.app.id=...          # обязателен — Deriv App ID
pushover.user.key=...     # опционален
pushover.app.token=...    # опционален
```

Парсится `com.zoosool.config.DerivAppConfig` (record + `Properties`). `pushover.*` читается, но по коду грепом не нашлось мест использования — похоже на задел на будущее (см. «Открытые вопросы»).

## Карта пакетов

```
com.zoosool
├── DerivDesktopClientApp     — JavaFX Application: composition root, DI руками в init()/start()/stop()
├── DerivExportHistory        — отдельный main(), выгрузка тиковой истории через ticks_history в CSV (JavaFX не нужен)
├── DerivTickTest             — отдельный main(), ручной smoke-тест цепочки PAT→accounts→otp→WS→ticks
├── config/
│   └── DerivAppConfig        — чтение config.deriv.properties
├── deriv/                    — весь WS/REST/бизнес-слой общения с Deriv
│   ├── DerivWsClient                     — WebSocketClient (Java-WebSocket), req_id-корреляция, push-роутинг
│   ├── DerivWebSocketClientFactory       — REST-логин: /accounts → выбор demo → /otp → создание DerivWsClient
│   ├── DefaultDerivConnector / DerivConnector — жизненный цикл соединения: connect/reconnect/ping/sendRequest
│   ├── DerivConnectorHolder              — volatile-держатель текущего DerivConnector (для сервисов вне connector'а)
│   ├── ConnectionState / ConnectionStateController / DefaultConnectionStateController — состояние соединения + слушатели
│   ├── DerivTickSubscriptionsService     — подписка на ticks по всем step-индексам
│   ├── DerivBalanceSubscriptionsService  — подписка на balance-стрим
│   ├── BalanceHandler / BalanceHolder    — обработка push-сообщений balance, хранение снапшота
│   ├── DerivCurrencyHolder               — текущая валюта аккаунта
│   ├── DerivTradingService               — buy/sell, poll proposal_open_contract до результата, ladder-логика ожидания
│   ├── DerivController / DerivOperations — тонкий фасад над DerivTradingService для UI (buy/sell/buySell/buySellS)
│   └── DerivWsClient (см. выше)
├── analyze/                   — конвейер обработки тиков и торговых решений
│   ├── TickHandler                       — разбор JSON tick-пуша → передача в router
│   ├── TickEventRouterService            — по одному worker-потоку на symbol (BlockingQueue + Executor)
│   ├── TickSymbolWorker                  — цикл одного worker'а: читает очередь, кормит TickStatsCalculator
│   ├── TickStatsCalculator / DefaultTickStatsCalculator / TickStatsCalculatorFactory — скользящие статистики по тикам
│   ├── TickDecisionEngineSink            — раздаёт снапшот статистики в UI-синки и в decision maker
│   ├── FanOutTickStatsSink               — рассылка снапшота нескольким TickStatsSink (сейчас — графику)
│   ├── TradeDecisionMaker / StreakFourFixedDurationTradeDecisionMaker — торговая стратегия (см. ниже)
│   ├── TradeHistoryRecorder, GlobalLevelTape, LogSnapshot, Resetable — вспомогательные для анализа/логирования
├── model/                     — records/DTO: ActiveSymbol, Balance, Contract, DerivConnection, DerivSession,
│                                 TickEvent, TickSample, TickStatsSnapshot, MaPoint, *SubscriptionInfo/Bundle,
│                                 AnalyzeContainer
├── enums/                     — TickAction, TickDecision, TickStatsState, TradeMode (SNAP | METRONOME)
├── state/
│   └── TradeWindowState       — JavaFX properties, единое состояние формы трейдинга (биндится в UI)
├── logger/
│   └── SnapTradeLogger        — асинхронный JSONL-логгер сделок (демон-поток), пишет в snap-trades/ и snap-virtual-trades/
├── safari/
│   └── SafariBridge           — открывает график сделки в Safari через `osascript` (**macOS-only**)
├── utils/
│   ├── LongRingBuffer, NumberStringUtils
└── window/                    — весь JavaFX UI (см. ниже)
    ├── DerivClientMainWindow  — главное окно (1893 строки): форма сделки, хоткеи, автотрейд, чарт-тумблер
    ├── TickChartView          — отрисовка тикового графика
    ├── TickStatsView          — панель статистики по тикам
    └── AppLogView             — лог-панель (см. подводные камни — сейчас реально пишет только в System.out)
```

### Торговая стратегия

`StreakFourFixedDurationTradeDecisionMaker` — единственная реализация `TradeDecisionMaker`. Это довольно сложный конечный автомат: money-management лестница ставок `1 → 2 → 4 → 8`, режимы win-rate (`INITIAL_*`, `REAL_*`, `RESUME_*` пороги и минимальные размеры выборки), фиксированная длительность контракта (5 тиков/секунд), режимы `SNAP` (сигнальный) и `METRONOME` (направление + ставка выставляются вручную через хоткеи UP/DOWN). Пишет две параллельные JSONL-истории: `snap-trades/` (реальные сделки) и `snap-virtual-trades/` (виртуальные/тестовые прогоны без реальной покупки, судя по имени и большому числу файлов в рабочей директории).

## WS-слой: как это устроено

Стек логина полностью REST→WS, **это не классический Deriv WS v3 API** (`{"authorize": token}`), а новый "Options" контур:

1. `DerivWebSocketClientFactory.getClient()`:
   - `GET https://api.derivws.com/trading/v1/options/accounts` (заголовки `Deriv-App-ID`, `Authorization: Bearer <PAT>`) → список аккаунтов.
   - Жёстко выбирается аккаунт с `account_type == "demo"` и `status == "active"`. Если такого нет — `IllegalStateException`, коннект не создаётся.
   - `POST .../accounts/{accountId}/otp` → одноразовый URL WebSocket-сессии с вшитым OTP-параметром.
   - Дополнительная защита: если `wsUrl` не содержит `/ws/demo` — бросается исключение ("URL не похож на demo-сокет"). Это единственный программный барьер от случайного коннекта к live.
   - Создаётся `DerivWsClient(URI, token, ...)` — сокет уже авторизован через OTP в URL, никакого `{"authorize": ...}` после `onOpen` не отправляется.

2. `DerivWsClient` (наследник `org.java_websocket.client.WebSocketClient`):
   - **Корреляция запрос/ответ:** каждый исходящий JSON получает инкрементальный `req_id` (`AtomicInteger`), кладётся в `Map<Integer, CompletableFuture<JsonNode>>` (`pending`). При входящем сообщении с тем же `req_id` — future завершается (`error` в ответе → `completeExceptionally`).
   - **Push-сообщения** (`msg_type == "tick"` / `"balance"` / `"pong"`) обрабатываются отдельно от req/response-путей и не проходят через `pending`.
   - Всё остальное с неизвестным `msg_type` просто логируется — авторы явно оставили это временно, "пока не подтверждена схема нового контура" (см. javadoc класса).
   - При `onClose`/`onError` все pending-futures проваливаются, дергается `disconnectListener` (используется `DefaultDerivConnector` для инвалидации соединения и реконнекта).

3. `DefaultDerivConnector` — конечный автомат поверх `DerivWsClient`:
   - Состояния: `DISCONNECTED → CONNECTING → CONNECTED`, плюс терминальное `CLOSED`.
   - `ping()` одновременно служит health-check'ом, триггером первого коннекта и способом получить текущую `DerivSession` (список активных символов + валюта).
   - После открытия сокета: `authorized()` (в новом контуре — просто факт `onOpen`) → `active_symbols` (`brief`) → подписка на тики по всем step-индексам (`DerivSession.stepIndices()`, символы, начинающиеся с `stpRNG` или `1HZ`) → подписка на `balance`. Только после этого коннектор публикует новый `DerivWsClient`/`DerivSession` и переключает состояние в `CONNECTED` (старый сокет при реконнекте закрывается уже после подмены).
   - `invalidate(cause, where)` — единая точка входа для любого сбоя (ошибка отправки, закрытие сокета, ошибка ping) — переводит в `DISCONNECTED` и сбрасывает тиковый конвейер (`tickHandler.onReconnect`).
   - Периодический пинг гоняется из `DerivDesktopClientApp.start()` каждые 20 секунд (`ScheduledExecutorService`), с начальной задержкой 10 секунд.

## UI-слой

Чистый **JavaFX** (Swing нигде не используется — проверено грепом по `javax.swing`). Точка входа — `DerivDesktopClientApp extends javafx.application.Application`. Композиция объектов (DI) делается вручную в `init()` — ни Spring, ни другого DI-контейнера нет.

- `DerivClientMainWindow` — главное окно (самый большой файл в проекте, ~1900 строк): форма сделки (стейк, символ, длительность, basis), кнопки BUY/SELL/BUY-SELL/BUY-SELL-smart, тумблер графика, обработка хоткеев (`UP`/`DOWN` — направление метронома, `SPACE` — автотрейд toggle и т. д. через `handleHotkey(KeyEvent)`, подключенный как event filter в `DerivDesktopClientApp.start()`).
- `TickChartView` — отрисовка тикового графика (получает данные через `FanOutTickStatsSink`).
- `TickStatsView` — панель статистики.
- `AppLogView` — обёртка над `TextArea`, но см. подводный камень ниже.
- `TradeWindowState` — центральный "ViewModel"-объект на JavaFX `Property`/`ObservableList` (`autoTradeEnabled`, `selectedAsset`, `stake`, `tradeMode`, `direction`, `balance` и т. д.), связывает UI, стратегию и WS-слой без прямых ссылок друг на друга.
- Мутации `TradeWindowState.setBalance()` и подобные явно маршалятся в FX-поток через `Platform.runLater`, если вызов пришёл не из FX-потока (важно — данные приходят из WS-потока).
- Окно создаётся с `stage.setAlwaysOnTop(true)`.

## Известные подводные камни

1. **⚠️ В `src/main/java/com/zoosool/DerivExportHistory.java` (строка 41) захардкожен настоящий Deriv PAT-токен, и он уже закоммичен в историю git** (первый коммит — `51f1ace`, на текущий момент ветка синхронизирована с `origin/main`, т. е. потенциально токен уже есть в удалённом репозитории). Комментарий в файле говорит "Не коммитить" — но это уже произошло. Токен нужно считать скомпрометированным и как минимум ротировать на стороне Deriv; из истории git его так просто не убрать (нужен rebase/filter-repo + force-push, что делать без явного разрешения владельца нельзя).
2. **`config.deriv.properties`** правильно добавлен в `.gitignore` и не отслеживается — но лежит в корне репозитория в виде обычного текстового файла с PAT в открытом виде. Убедиться, что это demo-токен, прежде чем что-либо запускать.
3. **`AppLogView.log()` фактически не пишет в UI** — вызов `area.appendText(...)` закомментирован, метод просто делает `System.out.println(msg)`. То есть лог-панель в окне визуально пустая; весь лог реально идёт только в консоль. Похоже на незавершённый рефакторинг/debug-состояние, а не осознанный дизайн.
4. **`req_id`-корреляция в `DerivWsClient` не гарантированно рабочая.** В javadoc класса прямо написано: не подтверждено, что новый Options-контур эхает `req_id` обратно; если нет — `sendRequest()`-future никогда не завершится (нет таймаута на уровне клиента). Тики при этом продолжают идти (push, мимо `pending`), так что "тики идут" не доказывает, что запрос-ответ работает.
5. **`SafariBridge` жёстко завязан на macOS** (`osascript`, приложение "Safari"). На любой другой ОС просто тихо ничего не сделает (`ProcessBuilder` упадёт, исключение проглочено пустым `catch`).
6. **`javafx.platform=mac-aarch64` активируется только Maven-профилем `mac-aarch64`** (mac + os.arch=aarch64). На Intel Mac/Linux/Windows classifier не резолвится автоматически — потребуется свой профиль/явное указание classifier.
7. **`config.deriv.properties` обязателен для старта**, но валидируется только на наличие непустых `deriv.app.token`/`deriv.app.id` — содержимое (что токен действительно demo/read-trade-scope) не проверяется программно нигде, кроме проверки `/ws/demo` в URL уже postfactum.
8. **Тестов нет.** `src/test/java/com/zoosool/analyze` существует, но пуст — несмотря на подключённый JUnit 5 и surefire, `mvn test` ничего реально не проверяет.
9. **`DerivExportHistory`/`DerivTickTest`** — это отдельные `main()`-классы вне JavaFX-приложения, которые совершенно не защищены проверкой demo-аккаунта (`DerivWebSocketClientFactory`'s логика туда не переиспользуется) и, как указано в пункте 1, содержат хардкод PAT. Их нельзя расценивать как безопасные к запуску по умолчанию.
10. **Рабочая директория усеяна артефактами прогонов**: `snap-trades/`, `snap-virtual-trades/` (не в `.gitignore`, `snap-virtual-trades/` сейчас untracked), `trade-data/` (в `.gitignore`), `history-export/`, `qwe.txt` — это данные предыдущих локальных запусков/экспериментов, не часть исходников приложения.

## Открытые вопросы

- Предназначение `pushover.user.key`/`pushover.app.token` в `DerivAppConfig` — поле читается, но по коду не нашлось ни одного места использования (нет HTTP-вызовов к Pushover). Мёртвый код/задел на будущее?
- Реальный статус `req_id`-эха в новом Options-контуре Deriv (см. подводный камень №4) — подтверждён ли он сейчас на практике, или предупреждение в javadoc всё ещё актуально?
- Назначение `qwe.txt` (в корне, содержит копию PAT) и `history-export/` — временные файлы или что-то, что нужно сохранить?
- `TickStatsView` и `TickChartView` не изучались построчно (только структурно) — если нужна детальная документация по формулам статистик/индикаторов, потребуется отдельный проход.
- Различие между `snap-trades/` и `snap-virtual-trades/` в логике `StreakFourFixedDurationTradeDecisionMaker` — предположил по названиям и обилию файлов, что второе это виртуальные/симуляционные прогоны, но явного комментария в коде, подтверждающего это, не нашёл.
