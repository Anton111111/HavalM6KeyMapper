package com.anton111111.haval.m6.keymapper.service

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.adayo.mcucommproxy.IMcuCommCallback
import com.adayo.mcucommproxy.McuCommManager
import com.anton111111.haval.m6.keymapper.MainActivity
import com.anton111111.haval.m6.keymapper.data.ButtonRule
import com.anton111111.haval.m6.keymapper.data.KeyAction
import com.anton111111.haval.m6.keymapper.data.MapperSettings
import com.anton111111.haval.m6.keymapper.data.OemKeyCatalog
import com.anton111111.haval.m6.keymapper.data.OemKeyCatalogLoader
import com.anton111111.haval.m6.keymapper.data.SettingsStore
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

class KeyMapperService : Service() {
    private val worker: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val handler = Handler(Looper.getMainLooper())
    private val store by lazy { SettingsStore(applicationContext) }
    @Volatile private var settings = MapperSettings()
    @Volatile private var catalog: OemKeyCatalog? = null
    @Volatile private var keyServiceBinder: IBinder? = null
    @Volatile private var mcuReady = false
    private var bound = false
    @Volatile private var filterApplied = false
    private var restorePending = false
    private var stopAfterRestore = false
    private val registeredGroups = mutableSetOf<Byte>()
    private val presses = mutableMapOf<Int, PressState>()
    private val pulses = mutableMapOf<String, ScheduledFuture<*>>()
    private val climateClient = HvacClient()
    private val shareInfo = ShareInfoClient()
    private val mediaKeys by lazy { MediaKeyDispatcher(this) }
    private val applyLock = Any()
    private var pendingApply: ScheduledFuture<*>? = null
    private var healthCheckTask: ScheduledFuture<*>? = null
    @Volatile private var applyInFlight = false
    @Volatile private var applyQueued = false
    @Volatile private var lastAppliedSignature: String? = null
    @Volatile private var applyRetryAttempt = 0
    @Volatile private var startupToastShown = false
    @Volatile private var filterLevelInitializedOnBinder = false


    private val mcuCallback = object : IMcuCommCallback {
        override fun mcuCommCallback(data: ByteArray?, length: Char) {
            if (data == null || length.code < 5 || length.code > data.size) return
            if ((data[0].toInt() and 0xff) != 0x81 || data[1].toInt() != 0) return
            val status = data[2].toInt() and 0xff
            val value = data[3].toInt() and 0xff
            val source = data[4].toInt() and 0xff
            handler.post { onButtonPacket(status, value, source) }
        }
    }

    private val keyConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            keyServiceBinder = service
            filterLevelInitializedOnBinder = false
            setStatus("OEM-служба кнопок подключена; ожидание MCU и настроек")
            applyCurrentConfiguration(APPLY_DEBOUNCE_AFTER_REBIND_MS, "service connected")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            keyServiceBinder = null
            filterApplied = false
            filterLevelInitializedOnBinder = false
            setStatus("Соединение с OEM-службой кнопок потеряно")
        }

        override fun onBindingDied(name: ComponentName?) {
            keyServiceBinder = null
            filterApplied = false
            filterLevelInitializedOnBinder = false
            setStatus("OEM-служба кнопок завершилась; выполняется повторное подключение")
            if (bound) runCatching { unbindService(this) }
            bound = false
            handler.postDelayed(::rebindKeyService, 1_000)
        }

        override fun onNullBinding(name: ComponentName?) {
            keyServiceBinder = null
            filterApplied = false
            filterLevelInitializedOnBinder = false
            if (bound) runCatching { unbindService(this) }
            bound = false
            setStatus("OEM-служба кнопок вернула пустое соединение")
            handler.postDelayed(::rebindKeyService, 5_000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        ServiceEventLogStore.initialize(applicationContext)
        ServiceEventLogStore.add(
            "Service: onCreate version=${appVersionLabel()}"
        )
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification("Запуск переназначения"))
        setStatus("Запуск переназначения кнопок")
        scope.launch {
            store.settings.collect { newSettings ->
                settings = newSettings
                BootStartupState.setServiceEnabled(applicationContext, newSettings.serviceEnabled)
                ServiceEventLogStore.setCaptureEnabled(applicationContext, newSettings.logCaptureEnabled)
                ServiceEventLogStore.add(
                    "Settings updated: enabled=${newSettings.serviceEnabled}, rules=${newSettings.rules.values.count(ButtonRule::overridesStock)}, quiet=${newSettings.quietMode}"
                )
                applyCurrentConfiguration(APPLY_DEBOUNCE_SETTINGS_MS, "settings changed")
            }
        }
        startHealthCheckLoop()
        worker.execute {
            try {
                ServiceEventLogStore.add("Startup: loading OEM key catalog")
                catalog = OemKeyCatalogLoader.load(this)
                ServiceEventLogStore.add("Startup: OEM key catalog loaded, buttons=${catalog?.buttons?.size ?: 0}")
            } catch (exception: Throwable) {
                Log.e(TAG, "Failed loading OEM key catalog", exception)
                rememberFailure("Не удалось прочитать конфигурацию OEM-кнопок", exception)
                setStatus("Не удалось прочитать конфигурацию OEM-кнопок: ${exception.message}")
            }
            try {
                ServiceEventLogStore.add("Startup: connecting MCU")
                connectMcu()
                ServiceEventLogStore.add("Startup: MCU connected")
            } catch (exception: Throwable) {
                Log.e(TAG, "Failed connecting to MCU", exception)
                rememberFailure("MCU недоступен", exception)
                setStatus("MCU недоступен: ${exception.message}")
            }
            handler.post { rebindKeyService() }
            applyCurrentConfiguration(APPLY_DEBOUNCE_AFTER_BOOT_MS, "startup")
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ServiceEventLogStore.add("Service: onStartCommand action=${intent?.action ?: "default"}")
        when (intent?.action) {
            ACTION_RESTORE, ACTION_STOP_AND_RESTORE -> {
                stopAfterRestore = true
                scope.launch { store.setServiceEnabled(false) }
                restorePending = true
                rebindKeyService()
                applyCurrentConfiguration(0, "restore command")
            }
            else -> rebindKeyService()
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        synchronized(applyLock) {
            pendingApply?.cancel(false)
            pendingApply = null
            healthCheckTask?.cancel(false)
            healthCheckTask = null
        }
        worker.execute {
            if (filterApplied) {
                runCatching { keyServiceBinder?.let(KeyServiceClient::restore) }
                    .onFailure { Log.e(TAG, "Failed restoring OEM keys on service destruction", it) }
            }
            registeredGroups.toList().forEach { group ->
                runCatching { McuCommManager.unregistMcuCommCallback(mcuCallback, group) }
                    .onFailure { Log.e(TAG, "Failed unregistering MCU callback for $group", it) }
            }
            pulses.keys.toList().forEach { key ->
                runCatching { climateClient.setBoolean(key, false) }
                    .onFailure { Log.e(TAG, "Failed clearing HVAC pulse $key", it) }
            }
            worker.shutdown()
        }
        if (bound) {
            runCatching { unbindService(keyConnection) }
                .onFailure { Log.e(TAG, "Failed unbinding OEM key service", it) }
        }
        super.onDestroy()
    }

    private fun connectMcu() {
        System.loadLibrary("mcucommproxy_jni")
        check(McuCommManager.connectMcuCommServer()) { "MCU server connection failed" }
        for (group in 0..13) {
            val id = group.toByte()
            if (McuCommManager.registMcuCommCallback(mcuCallback, id)) {
                registeredGroups += id
            }
        }
        check(registeredGroups.isNotEmpty()) { "No MCU callback groups registered" }
        mcuReady = true
        setStatus("MCU подключён; групп подписки: ${registeredGroups.size}")
    }

    private fun rebindKeyService() {
        if (bound) return
        val intent = Intent().setComponent(ComponentName(KeyServiceClient.PACKAGE, KeyServiceClient.SERVICE))
        try {
            bound = bindService(intent, keyConnection, Context.BIND_AUTO_CREATE)
            if (!bound) setStatus("Не удалось подключиться к OEM-службе кнопок")
        } catch (exception: SecurityException) {
            setStatus("Нет доступа к OEM-службе кнопок: ${exception.message}")
        }
    }

    private fun applyCurrentConfiguration(delayMs: Long = 0L, reason: String = "update") {
        synchronized(applyLock) {
            pendingApply?.cancel(false)
            pendingApply = worker.schedule({ runApply(reason) }, delayMs, TimeUnit.MILLISECONDS)
        }
    }

    private fun runApply(reason: String) {
        synchronized(applyLock) {
            if (applyInFlight) {
                applyQueued = true
                return
            }
            applyInFlight = true
        }
        var runQueued = false
        try {
            executeApply(reason)
        } finally {
            synchronized(applyLock) {
                applyInFlight = false
                if (applyQueued) {
                    applyQueued = false
                    runQueued = true
                }
            }
            if (runQueued) applyCurrentConfiguration(0, "queued")
        }
    }

    private fun executeApply(reason: String) {
        val currentCatalog = catalog
        val recoveryMarkerPending = recoveryPending()
        ServiceEventLogStore.add(
            "Apply started: reason=$reason, enabled=${settings.serviceEnabled}, rules=${settings.rules.values.count(ButtonRule::overridesStock)}, mcuReady=$mcuReady, recoveryPending=$recoveryMarkerPending, restorePending=$restorePending"
        )
        val shouldRestore = restorePending || !settings.serviceEnabled

        if (shouldRestore) {
            val signature = "RESTORE"
            if (lastAppliedSignature == signature && !restorePending) return
            applyWithRetry(signature, reason) { activeBinder ->
                var restored = false
                if (filterApplied && filterLevelInitializedOnBinder) {
                    ServiceEventLogStore.add("Applying OEM restore via transaction code 6")
                    KeyServiceClient.restore(activeBinder)
                    filterApplied = false
                    restored = true
                } else if (filterApplied) {
                    ServiceEventLogStore.add(
                        "Skipping OEM restore: binder level is not initialized in this process"
                    )
                    filterApplied = false
                } else if (recoveryMarkerPending) {
                    if (currentCatalog != null) {
                        val fullWhitelist = currentCatalog.allButtonNames.toTypedArray()
                        ServiceEventLogStore.add(
                            "Recovery marker found; applying full OEM whitelist (${fullWhitelist.size} keys)"
                        )
                        KeyServiceClient.disable(activeBinder, fullWhitelist)
                        filterLevelInitializedOnBinder = true
                        restored = true
                    } else {
                        ServiceEventLogStore.add(
                            "Recovery marker found; restore deferred until OEM catalog is loaded"
                        )
                    }
                }
                if (restored) {
                    clearRecoveryPending()
                    setStatus("Штатная обработка OEM-кнопок восстановлена")
                } else {
                    setStatus(if (settings.serviceEnabled) "Ожидание MCU" else "Переназначение выключено")
                }
                restorePending = false
                if (stopAfterRestore) {
                    stopAfterRestore = false
                    stopSelf()
                }
            }
            return
        }

        if (currentCatalog == null) {
            setStatus("OEM-конфигурация кнопок недоступна")
            return
        }
        if (!mcuReady) {
            setStatus("Переназначение не включено: поток MCU недоступен; OEM-кнопки восстановлены")
            return
        }

        val rules = settings.rules.values.filter(ButtonRule::overridesStock)
        if (rules.isEmpty()) {
            val signature = "RESTORE"
            if (lastAppliedSignature == signature && !recoveryPending()) return
            applyWithRetry(signature, reason) { activeBinder ->
                var restored = false
                if (filterApplied && filterLevelInitializedOnBinder) {
                    ServiceEventLogStore.add("No remaps configured; restoring OEM handling")
                    KeyServiceClient.restore(activeBinder)
                    filterApplied = false
                    restored = true
                } else if (filterApplied) {
                    ServiceEventLogStore.add(
                        "Skipping OEM restore for empty rules: binder level is not initialized in this process"
                    )
                    filterApplied = false
                } else if (recoveryPending()) {
                    val fullWhitelist = currentCatalog.allButtonNames.toTypedArray()
                    ServiceEventLogStore.add(
                        "No remaps configured; clearing recovery marker via full whitelist (${fullWhitelist.size} keys)"
                    )
                    KeyServiceClient.disable(activeBinder, fullWhitelist)
                    filterLevelInitializedOnBinder = true
                    restored = true
                }
                if (restored) {
                    clearRecoveryPending()
                }
                setStatus("Служба активна; переопределённых кнопок пока нет")
            }
            return
        }

        val whitelist = KeyServiceClient.whitelist(currentCatalog, settings)
        val signature = "DISABLE:" + whitelist.sorted().joinToString("|")
        if (lastAppliedSignature == signature && filterApplied && !recoveryPending()) return
        applyWithRetry(signature, reason) { activeBinder ->
            val signatureChanged = lastAppliedSignature != signature
            if (signatureChanged && filterApplied && filterLevelInitializedOnBinder) {
                ServiceEventLogStore.add("Whitelist changed; restoring before apply")
                KeyServiceClient.restore(activeBinder)
                filterApplied = false
                clearRecoveryPending()
            } else if (signatureChanged && filterApplied) {
                ServiceEventLogStore.add(
                    "Whitelist changed; skipping restore because binder level is not initialized in this process"
                )
                filterApplied = false
                if (recoveryPending()) clearRecoveryPending()
            }
            persistRecoveryPending()
            ServiceEventLogStore.add("Applying OEM whitelist; remapped buttons=${rules.size}, whitelist=${whitelist.size}")
            KeyServiceClient.disable(activeBinder, whitelist)
            filterLevelInitializedOnBinder = true
            filterApplied = true
            setStatus("Переназначение активно; фильтруется кнопок: "+rules.size)
            maybeShowStartupToast(rules.size)
        }
    }

    private fun applyWithRetry(signature: String, reason: String, action: (IBinder) -> Unit) {
        val delays = APPLY_RETRY_BACKOFF_MS
        var attempt = 0
        while (true) {
            val activeBinder = keyServiceBinder
            if (activeBinder == null) {
                rebindKeyService()
                val delay = delays[minOf(attempt, delays.lastIndex)]
                applyRetryAttempt = attempt + 1
                applyCurrentConfiguration(delay, "binder missing retry")
                return
            }
            try {
                action(activeBinder)
                lastAppliedSignature = signature
                applyRetryAttempt = 0
                return
            } catch (exception: Throwable) {
                Log.e(TAG, "Failed applying OEM key filter", exception)
                rememberFailure("Ошибка применения фильтра OEM-кнопок", exception)
                ServiceEventLogStore.add(
                    "Apply failed: attempt=${attempt + 1}, reason=${exception.message ?: exception::class.java.simpleName}"
                )
                if (attempt >= MAX_APPLY_RETRIES - 1) {
                    applyRetryAttempt = 0
                    runCatching {
                        keyServiceBinder?.let(KeyServiceClient::restore)
                        filterApplied = false
                        if (recoveryPending()) clearRecoveryPending()
                    }
                    setStatus("Ошибка применения фильтра; включён fail-safe")
                    forceRebindKeyService()
                    applyCurrentConfiguration(HEALTH_CHECK_INTERVAL_MS, "fail-safe")
                    return
                }
                val delay = delays[minOf(attempt, delays.lastIndex)]
                attempt += 1
                applyRetryAttempt = attempt
                setStatus("Ошибка применения фильтра; повтор через "+delay+"мс")
                forceRebindKeyService()
                applyCurrentConfiguration(delay, "retry "+attempt)
                return
            }
        }
    }

    private fun forceRebindKeyService() {
        handler.post {
            if (bound) {
                runCatching { unbindService(keyConnection) }
                    .onFailure { Log.e(TAG, "Failed unbinding OEM key service during rebind", it) }
                bound = false
            }
            keyServiceBinder = null
            filterApplied = false
            filterLevelInitializedOnBinder = false
            rebindKeyService()
        }
    }

    private fun startHealthCheckLoop() {
        synchronized(applyLock) {
            healthCheckTask?.cancel(false)
            healthCheckTask = worker.scheduleAtFixedRate({
                if (settings.serviceEnabled || recoveryPending() || restorePending || applyRetryAttempt > 0) {
                    applyCurrentConfiguration(0, "health-check")
                }
            }, HEALTH_CHECK_INITIAL_DELAY_MS, HEALTH_CHECK_INTERVAL_MS, TimeUnit.MILLISECONDS)
        }
    }

    private fun onButtonPacket(status: Int, value: Int, source: Int) {
        val buttonTitle = catalog?.buttons?.firstOrNull { it.value == value }?.title
            ?: "0x${value.toString(16).uppercase()}"
        val statusName = packetStatusName(status)
        ServiceEventLogStore.add(
            "MCU packet 0x81/0x00: status=$statusName($status), button=$buttonTitle (0x${value.toString(16).uppercase()}), source=0x${source.toString(16).uppercase()}"
        )
        val rule = settings.rules[value]
        if (status == 1 || status == 0) {
            when {
                rule == null || !rule.overridesStock() ->
                    ServiceEventLogStore.add(
                        "Button $buttonTitle $statusName: no event (no remap)"
                    )
                !filterApplied ->
                    ServiceEventLogStore.add(
                        "Button $buttonTitle $statusName: no event (remap inactive)"
                    )
                else ->
                    ServiceEventLogStore.add(
                        "Button $buttonTitle $statusName: waiting for gesture resolution"
                    )
            }
        }
        if (!filterApplied || rule == null || !rule.overridesStock()) return
        val id = source * 256 + value
        val now = android.os.SystemClock.elapsedRealtime()
        when (status) {
            0 -> {
                presses.remove(id)?.timeout?.let(handler::removeCallbacks)
                executeGesture(rule, false, buttonTitle)
            }
            1 -> {
                if (presses[id] == null) {
                    val press = PressState()
                    // Runs on the single worker thread before any gesture of this press, so the
                    // gesture sees the stock state from the moment the button went down.
                    worker.execute { press.stockModeAtStart = stockKeyMode() }
                    press.timeout = Runnable {
                        val current = presses[id]
                        if (current === press && !current.longSent) {
                            current.longSent = true
                            executeGesture(rule, true, buttonTitle, press)
                        }
                    }
                    presses[id] = press
                    handler.postDelayed(press.timeout!!, LONG_PRESS_MS)
                }
            }
            2 -> {
                val press = presses.remove(id) ?: return
                press.timeout?.let(handler::removeCallbacks)
                if (!press.longSent) {
                    executeGesture(rule, now - press.startedAt >= LONG_PRESS_MS, buttonTitle, press)
                }
            }
            3 -> {
                val press = presses.getOrPut(id) { PressState() }
                press.timeout?.let(handler::removeCallbacks)
                if (!press.longSent) {
                    press.longSent = true
                    executeGesture(rule, true, buttonTitle, press)
                }
            }
            else -> {
                ServiceEventLogStore.add("Button $buttonTitle: unsupported packet status $status")
            }
        }
    }

    private fun executeGesture(
        rule: ButtonRule,
        longPress: Boolean,
        buttonTitle: String,
        press: PressState? = null,
    ) {
        val pressType = if (longPress) "long press" else "short press"
        if (!rule.dependsOnForegroundApp() && rule.actions.action(longPress) == KeyAction.DISABLE) {
            ServiceEventLogStore.add("Button $buttonTitle ($pressType): no event")
            return
        }
        worker.execute {
            // During a call or the rear view camera KeyEventService applies its own key level
            // instead of ours, so the stock UI keeps the buttons it expects. Our remaps stay out
            // of the way entirely. The state at press start counts too: hanging up switches the
            // audio source away from the call before the button is released.
            val stockMode = press?.stockModeAtStart ?: stockKeyMode()
            if (stockMode != null) {
                ServiceEventLogStore.add("Button $buttonTitle ($pressType): ignored during $stockMode")
                return@execute
            }
            // The foreground app is looked up only for buttons with per-app overrides.
            val actions = if (rule.dependsOnForegroundApp()) {
                val topActivity = getTopActivityComponentName()
                val override = rule.appOverride(topActivity?.packageName)
                ServiceEventLogStore.add(
                    "Button $buttonTitle ($pressType): topActivity=" +
                        (topActivity?.flattenToShortString() ?: "unavailable") +
                        ", actions=" + (override?.let { "override ${it.packageName}" } ?: "button")
                )
                override?.actions ?: rule.actions
            } else {
                rule.actions
            }
            val action = actions.action(longPress)
            if (action == KeyAction.DISABLE) {
                ServiceEventLogStore.add("Button $buttonTitle ($pressType): no event")
                return@execute
            }
            try {
                when (action) {
                    KeyAction.CLIMATE_TEMP_UP -> pulseClimate("ac_temp_inc_front_b")
                    KeyAction.CLIMATE_TEMP_DOWN -> pulseClimate("ac_temp_dec_front_b")
                    KeyAction.CLIMATE_FAN_UP -> pulseClimate("ac_blower_speed_inc_front_b")
                    KeyAction.CLIMATE_FAN_DOWN -> pulseClimate("ac_blower_speed_dec_front_b")
                    KeyAction.CLIMATE_AC_TOGGLE -> toggleClimate("ac_cold_status_b")
                    KeyAction.CLIMATE_RECIRC_TOGGLE -> {
                        val mode = climateClient.getInt("ac_loop_mode3_i")
                        check(climateClient.setInt("ac_loop_mode3_i", if (mode == 1) 0 else 1)) {
                            "HVAC rejected recirculation toggle"
                        }
                    }
                    KeyAction.CLIMATE_AUTO_ON -> check(climateClient.setBoolean("ac_auto_front_b", true)) {
                        "HVAC rejected AUTO on"
                    }
                    KeyAction.CLIMATE_FRONT_DEFROST_TOGGLE -> toggleClimate("ac_defrost_icon_b")
                    KeyAction.CLIMATE_AIRFLOW_CYCLE -> {
                        val current = climateClient.getInt("ac_blowermode_front_i")
                        // Same order as the mode buttons in the stock climate app, left to right.
                        // Any other mode (auto, off, defrost) starts the cycle from the first one.
                        val next = AIRFLOW_MODES.getOrElse(AIRFLOW_MODES.indexOf(current) + 1) {
                            AIRFLOW_MODES.first()
                        }
                        ServiceEventLogStore.add("Airflow mode $current -> $next")
                        check(climateClient.setInt("ac_blowermode_front_i", next)) {
                            "HVAC rejected airflow mode $next"
                        }
                    }
                    KeyAction.MEDIA_VOLUME_UP -> mediaKeys.dispatch(MediaCommand.VOLUME_UP)
                    KeyAction.MEDIA_VOLUME_DOWN -> mediaKeys.dispatch(MediaCommand.VOLUME_DOWN)
                    KeyAction.MEDIA_PLAY -> mediaKeys.dispatch(MediaCommand.PLAY)
                    KeyAction.MEDIA_PAUSE -> mediaKeys.dispatch(MediaCommand.PAUSE)
                    KeyAction.MEDIA_NEXT -> mediaKeys.dispatch(MediaCommand.NEXT)
                    KeyAction.MEDIA_PREVIOUS -> mediaKeys.dispatch(MediaCommand.PREVIOUS)
                    KeyAction.MEDIA_NEXT_SOURCE -> mediaKeys.dispatch(MediaCommand.NEXT_SOURCE)
                    KeyAction.PHONE_CALL -> mediaKeys.dispatch(MediaCommand.PHONE_CALL)
                    KeyAction.APP_LAUNCH -> {
                        val appPackage = actions.appPackage(longPress)
                        if (appPackage.isNullOrBlank()) {
                            ServiceEventLogStore.add(
                                "Button $buttonTitle ($pressType): app launch skipped; app not selected"
                            )
                            return@execute
                        }
                        launchApp(appPackage)
                    }
                    KeyAction.DISABLE -> Unit
                }
                ServiceEventLogStore.add("Button $buttonTitle ($pressType): executed ${action.name}")
                setStatus("Выполнено: ${action.title}")
            } catch (exception: Throwable) {
                Log.e(TAG, "Failed executing ${action.name}", exception)
                rememberFailure("Ошибка действия «${action.title}»", exception)
                ServiceEventLogStore.add(
                    "Button $buttonTitle ($pressType): action ${action.name} failed: ${exception.message}"
                )
                setStatus("Ошибка действия «${action.title}»: ${exception.message}")
            }
        }
    }

    /**
     * The stock mode whose KeyEventService level owns the buttons right now ("call" or "camera"),
     * or null. A state that cannot be read counts as inactive, so remaps keep working.
     */
    private fun stockKeyMode(): String? =
        when {
            stockStateActive("call", shareInfo::isCalling) -> "call"
            stockStateActive("camera", shareInfo::isCameraRunning) -> "camera"
            else -> null
        }

    private fun stockStateActive(name: String, lookup: () -> Boolean): Boolean =
        try {
            lookup()
        } catch (exception: Throwable) {
            Log.w(TAG, "Stock $name state lookup failed", exception)
            ServiceEventLogStore.add(
                "Stock $name state lookup failed: ${exception.message ?: exception::class.java.simpleName}"
            )
            false
        }

    @Suppress("DEPRECATION")
    private fun getTopActivityComponentName(): ComponentName? {
        val activityManager = getSystemService(ActivityManager::class.java) ?: run {
            ServiceEventLogStore.add("Top activity lookup unavailable: ActivityManager not found")
            return null
        }
        return try {
            activityManager.getRunningTasks(1).firstOrNull()?.topActivity
        } catch (exception: SecurityException) {
            ServiceEventLogStore.add(
                "Top activity lookup denied: ${exception.message ?: exception::class.java.simpleName}"
            )
            null
        }
    }

    private fun toggleClimate(key: String) {
        val enabled = climateClient.getBoolean(key)
        check(climateClient.setBoolean(key, !enabled)) { "HVAC rejected toggle $key" }
    }

    private fun pulseClimate(key: String) {
        check(climateClient.setBoolean(key, true)) { "HVAC rejected pulse $key" }
        pulses.remove(key)?.cancel(false)
        pulses[key] = worker.schedule({
            try {
                check(climateClient.setBoolean(key, false)) { "HVAC rejected pulse release $key" }
                pulses.remove(key)
            } catch (exception: Throwable) {
                Log.e(TAG, "Failed releasing HVAC pulse $key", exception)
                rememberFailure("Не удалось завершить климатическую команду $key", exception)
                setStatus("Не удалось завершить климатическую команду $key: ${exception.message}")
            }
        }, HVAC_PULSE_MS, TimeUnit.MILLISECONDS)
    }

    private fun launchApp(appPackage: String) {
        val launchIntent = packageManager.getLaunchIntentForPackage(appPackage)
        checkNotNull(launchIntent) { "Приложение $appPackage не найдено или не поддерживает запуск" }
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        startActivity(launchIntent)
    }

    private fun recoveryPending(): Boolean =
        getSharedPreferences(PREFERENCES, MODE_PRIVATE).getBoolean(RECOVERY_PENDING, false)

    private fun persistRecoveryPending() {
        check(getSharedPreferences(PREFERENCES, MODE_PRIVATE).edit()
            .putBoolean(RECOVERY_PENDING, true).commit()) {
            "Could not persist OEM filter recovery marker"
        }
    }

    private fun clearRecoveryPending() {
        check(getSharedPreferences(PREFERENCES, MODE_PRIVATE).edit()
            .remove(RECOVERY_PENDING).commit()) {
            "OEM filter restored but recovery marker could not be cleared"
        }
    }

    private fun setStatus(message: String) {
        ServiceEventLogStore.add("Status: $message")
        getSharedPreferences(PREFERENCES, MODE_PRIVATE).edit().putString(STATUS, message).apply()
        handler.post { notificationManager()?.notify(NOTIFICATION_ID, buildNotification(message)) }
    }

    private fun maybeShowStartupToast(remappedCount: Int) {
        if (startupToastShown || settings.quietMode) return
        startupToastShown = true
        handler.post {
            Toast.makeText(
                applicationContext,
                "Сервис запущен, переопределено кнопок: $remappedCount",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun packetStatusName(status: Int): String = when (status) {
        0 -> "SINGLE"
        1 -> "DOWN"
        2 -> "UP"
        3 -> "LONG_PRESS"
        else -> "UNKNOWN"
    }

    private fun rememberFailure(contextMessage: String, throwable: Throwable) {
        val details = buildString {
            append("Источник: KeyMapperService\n")
            append("Контекст: ").append(contextMessage).append('\n')
            append("Поток: ").append(Thread.currentThread().name).append('\n')
            append(throwable.stackTraceToString())
        }
        getSharedPreferences(PREFERENCES, MODE_PRIVATE).edit().putString(LAST_JAVA_CRASH, details).apply()
    }

    private fun appVersionLabel(): String {
        val packageInfo = packageManager.getPackageInfo(packageName, 0)
        val versionName = packageInfo.versionName ?: "unknown"
        @Suppress("DEPRECATION")
        val versionCode = packageInfo.longVersionCode
        return "$versionName($versionCode)"
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Haval key mapper",
            NotificationManager.IMPORTANCE_LOW,
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(message: String): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Haval M6 Key Mapper")
            .setContentText(message.take(120))
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(openApp)
            .setOngoing(true)
            .build()
    }

    private fun notificationManager(): NotificationManager? =
        getSystemService(NotificationManager::class.java)

    private class PressState(
        val startedAt: Long = android.os.SystemClock.elapsedRealtime(),
        var longSent: Boolean = false,
        var timeout: Runnable? = null,
    ) {
        /** Stock mode when the button went down, see [stockKeyMode]. */
        @Volatile var stockModeAtStart: String? = null
    }

    companion object {
        const val ACTION_RESTORE = "com.anton111111.haval.m6.keymapper.RESTORE"
        const val ACTION_STOP_AND_RESTORE = "com.anton111111.haval.m6.keymapper.STOP_AND_RESTORE"
        private const val TAG = "HavalKeyMapper"
        private const val CHANNEL_ID = "key_mapper"
        private const val NOTIFICATION_ID = 101
        private const val PREFERENCES = "runtime"
        private const val STATUS = "status"
        private const val LAST_JAVA_CRASH = "last_java_crash"
        private const val RECOVERY_PENDING = "oem_filter_recovery_pending"
        private const val LONG_PRESS_MS = 800L
        private const val HVAC_PULSE_MS = 300L

        /** Values of ac_blowermode_front_i: face, feet, face+feet, windshield+feet. */
        private val AIRFLOW_MODES = intArrayOf(1, 3, 2, 4)
        private const val APPLY_DEBOUNCE_AFTER_BOOT_MS = 1_500L
        private const val APPLY_DEBOUNCE_AFTER_REBIND_MS = 1_000L
        private const val APPLY_DEBOUNCE_SETTINGS_MS = 150L
        private const val HEALTH_CHECK_INITIAL_DELAY_MS = 3_000L
        private const val HEALTH_CHECK_INTERVAL_MS = 15_000L
        private const val MAX_APPLY_RETRIES = 4
        private val APPLY_RETRY_BACKOFF_MS = longArrayOf(200L, 500L, 1_000L, 2_000L)
    }
}
