package com.anton111111.haval.m6.keymapper

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.ViewTimeline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.viewmodel.compose.viewModel
import com.anton111111.haval.m6.keymapper.data.AppOverride
import com.anton111111.haval.m6.keymapper.data.ButtonDefinition
import com.anton111111.haval.m6.keymapper.data.ButtonRule
import com.anton111111.haval.m6.keymapper.data.KeyAction
import com.anton111111.haval.m6.keymapper.data.KeyMapperViewModel
import com.anton111111.haval.m6.keymapper.data.LaunchableApp
import com.anton111111.haval.m6.keymapper.data.MapperUiState
import com.anton111111.haval.m6.keymapper.data.PressActions
import com.anton111111.haval.m6.keymapper.data.SINGLE_EVENT_BUTTON_KEYS
import com.anton111111.haval.m6.keymapper.data.requiresAppSelection
import com.anton111111.haval.m6.keymapper.service.ServiceEventLogStore
import com.anton111111.haval.m6.keymapper.service.ServiceLogEntry

class MainActivity : ComponentActivity() {
    private var crashForSave: String? = null
    private val saveCrashLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        val crash = crashForSave
        if (uri != null && crash != null) {
            runCatching {
                contentResolver.openOutputStream(uri)
                    ?.use { it.write(crash.toByteArray(Charsets.UTF_8)) }
                    ?: error("Не удалось открыть выбранный файл")
            }.onFailure {
                android.widget.Toast.makeText(
                    this,
                    "Не удалось сохранить: ${it.message}",
                    android.widget.Toast.LENGTH_LONG
                ).show()
            }.onSuccess {
                android.widget.Toast.makeText(
                    this,
                    "Сбой сохранён",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            HavalM6Theme {
                KeyMapperScreen(viewModel())
            }
        }
    }

    fun shareCrash(crash: String) {
        val file = java.io.File(cacheDir, "haval-key-mapper-crash.txt")
        file.writeText(crash, Charsets.UTF_8)
        val uri = androidx.core.content.FileProvider.getUriForFile(
            this,
            "$packageName.fileprovider",
            file,
        )
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, crash)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(share, "Отправить отчёт о сбое"))
    }

    fun saveCrash(crash: String) {
        crashForSave = crash
        saveCrashLauncher.launch("haval-key-mapper-crash.txt")
    }

    fun shareServiceLog(logText: String) {
        val file = java.io.File(cacheDir, "haval-key-mapper-service-log.txt")
        file.writeText(logText, Charsets.UTF_8)
        val uri = androidx.core.content.FileProvider.getUriForFile(
            this,
            "$packageName.fileprovider",
            file,
        )
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(share, "Поделиться логом сервиса"))
    }
}

@Composable
private fun KeyMapperScreen(viewModel: KeyMapperViewModel) {
    val state by viewModel.state.collectAsState()
    val serviceLogs by remember { ServiceEventLogStore.logs }.collectAsState()
    val activity = LocalActivity.current as? MainActivity
    KeyMapperContent(
        state = state,
        serviceLogs = serviceLogs,
        serviceLogCaptureEnabled = state.settings.logCaptureEnabled,
        onSetServiceEnabled = viewModel::setServiceEnabled,
        quietMode = state.settings.quietMode,
        onSetQuietMode = viewModel::setQuietMode,
        onRestoreStockKeys = viewModel::restoreStockKeys,
        onSetAction = viewModel::setAction,
        onSetAppLaunch = viewModel::setAppLaunch,
        onAddAppOverride = viewModel::addAppOverride,
        onRemoveAppOverride = viewModel::removeAppOverride,
        onSetRemapEnabled = viewModel::setRemapEnabled,
        onClearLastCrash = viewModel::clearLastCrash,
        onShareCrash = { crash -> activity?.shareCrash(crash) },
        onSaveCrash = { crash -> activity?.saveCrash(crash) },
        onSetServiceLogCaptureEnabled = viewModel::setServiceLogCaptureEnabled,
        onClearServiceLog = ServiceEventLogStore::clear,
        onShareServiceLog = { activity?.shareServiceLog(ServiceEventLogStore.exportText()) },
    )
}

@Composable
private fun KeyMapperContent(
    state: MapperUiState,
    serviceLogs: List<ServiceLogEntry>,
    serviceLogCaptureEnabled: Boolean,
    onSetServiceEnabled: (Boolean) -> Unit,
    quietMode: Boolean,
    onSetQuietMode: (Boolean) -> Unit,
    onRestoreStockKeys: () -> Unit,
    onSetAction: (Int, String?, Boolean, KeyAction) -> Unit,
    onSetAppLaunch: (Int, String?, Boolean, String) -> Unit,
    onAddAppOverride: (Int, String) -> Unit,
    onRemoveAppOverride: (Int, String) -> Unit,
    onSetRemapEnabled: (ButtonDefinition, Boolean) -> Unit,
    onClearLastCrash: () -> Unit,
    onShareCrash: (String) -> Unit,
    onSaveCrash: (String) -> Unit,
    onSetServiceLogCaptureEnabled: (Boolean) -> Unit,
    onClearServiceLog: () -> Unit,
    onShareServiceLog: () -> Unit,
) {
    var showCrashDialog by remember { mutableStateOf(false) }
    var showServiceLogDialog by remember { mutableStateOf(false) }
    Scaffold { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text("Haval M6 Key Mapper", style = MaterialTheme.typography.headlineSmall)
            }
            item {
                AuthorInfoBlock()
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        modifier = Modifier.weight(1f),
                        color = HavalColorSuccess,
                        text = state.status,
                        style = MaterialTheme.typography.headlineSmall
                    )
                    IconButton(
                        onClick = { showServiceLogDialog = true },
                    ) {
                        Icon(
                            imageVector = Icons.Default.ViewTimeline,
                            contentDescription = null,
                            modifier = Modifier.size(32.dp)
                        )
                    }
                }
            }
            state.error?.let { error ->
                item {
                    Text(error, color = MaterialTheme.colorScheme.error)
                }
            }
            state.lastCrash?.let {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ),
                    ) {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                "Обнаружен сбой предыдущего запуска",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Button(
                                    onClick = { showCrashDialog = true },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.onError,
                                        contentColor = MaterialTheme.colorScheme.error,
                                    ),
                                ) {
                                    Text("Открыть отчёт")
                                }
                                OutlinedButton(
                                    onClick = onClearLastCrash,
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        contentColor = MaterialTheme.colorScheme.onError,
                                    ),
                                ) {
                                    Text("Очистить")
                                }
                            }
                        }
                    }
                }
            }
            item {
                Text(
                    "Включите «Фоновое переназначение», затем в карточке нужной кнопки включите " +
                            "«Переназначить» и выберите действия для короткого и длинного нажатия. " +
                            "Пока переназначение кнопки включено, её штатная функция отключена " +
                            "для обоих видов нажатия. Чтобы вернуть заводское поведение, выключите " +
                            "«Переназначить» в карточке кнопки или нажмите «Восстановить штатные кнопки и выключить». " +
                            "Кнопкой «Добавить переназначение для приложения» можно задать отдельные " +
                            "действия, которые срабатывают, только когда выбранное приложение на экране.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Когда переназначение не действует:\n" +
                            "• Во время звонка. Все переназначения временно отключаются.\n" +
                            "• Пока включена камера заднего хода. \n" +
                            "• Пока выключено «Фоновое переназначение» или сервис ещё запускается " +
                            "после включения ГУ.\n" +
                            "После окончания звонка или выключения камеры переназначения снова работают " +
                            "без перезапуска.",
                    color = HavalColorWarning
                )
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Фоновое переназначение",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    HavalSwitch(
                        checked = state.settings.serviceEnabled,
                        onCheckedChange = onSetServiceEnabled,
                        enabled = !state.loading,
                    )
                }
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Тихий режим (без Toast)",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge
                    )
                    HavalSwitch(
                        checked = quietMode,
                        onCheckedChange = onSetQuietMode,
                        enabled = !state.loading,
                    )
                }
                Text(
                    "Если включен тихий режим тогда на старте сервиса не будет отображаться Toast уведомление о том что сервис запущен. " +
                            "Включение/выключение тихого режима не требует перезапуска сервиса.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            item {
                Button(
                    onClick = onRestoreStockKeys,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.tertiary,
                        contentColor = MaterialTheme.colorScheme.onTertiary,
                    )
                ) {
                    Icon(
                        imageVector = Icons.Default.Restore,
                        contentDescription = null
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("Восстановить штатные кнопки и выключить")
                }
            }
            items(state.definitions, key = ButtonDefinition::value) { button ->
                ButtonCard(
                    button = button,
                    rule = state.settings.rules[button.value] ?: ButtonRule(button.value),
                    launchableApps = state.launchableApps,
                    onAction = { owner, long, action ->
                        onSetAction(
                            button.value,
                            owner,
                            long,
                            action
                        )
                    },
                    onAppLaunch = { owner, long, packageName ->
                        onSetAppLaunch(button.value, owner, long, packageName)
                    },
                    onAddAppOverride = { onAddAppOverride(button.value, it) },
                    onRemoveAppOverride = { onRemoveAppOverride(button.value, it) },
                    onRemapEnabled = { onSetRemapEnabled(button, it) },
                )
            }
        }
    }

    if (showCrashDialog) {
        val crash = state.lastCrash
        if (crash != null) {
            AlertDialog(
                onDismissRequest = { showCrashDialog = false },
                title = { Text("Отчёт о сбое") },
                text = {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState()),
                    ) {
                        Text(crash)
                    }
                },
                confirmButton = {
                    TextButton(onClick = { onShareCrash(crash) }) { Text("Поделиться") }
                },
                dismissButton = {
                    TextButton(onClick = { onSaveCrash(crash) }) { Text("Сохранить в Downloads") }
                },
            )
        }
    }

    if (showServiceLogDialog) {
        ServiceLogDialog(
            logs = serviceLogs,
            captureEnabled = serviceLogCaptureEnabled,
            onToggleCapture = { onSetServiceLogCaptureEnabled(!serviceLogCaptureEnabled) },
            onClear = onClearServiceLog,
            onShare = onShareServiceLog,
            onClose = { showServiceLogDialog = false },
        )
    }
}

@Composable
private fun ServiceLogDialog(
    logs: List<ServiceLogEntry>,
    captureEnabled: Boolean,
    onToggleCapture: () -> Unit,
    onClear: () -> Unit,
    onShare: () -> Unit,
    onClose: () -> Unit,
) {
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(onClick = onToggleCapture) {
                        Text(if (captureEnabled) "Выключить лог" else "Включить лог")
                    }
                    Button(onClick = onClear) { Text("Очистить") }
                    Button(onClick = onShare) { Text("Поделиться") }
                    OutlinedButton(onClick = onClose) { Text("Закрыть") }
                }
                if (logs.isEmpty()) {
                    Text("Лог пока пуст")
                } else {
                    val listState = rememberLazyListState()
                    LaunchedEffect(logs.size) {
                        listState.scrollToItem(logs.lastIndex)
                    }
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        state = listState,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(logs) { entry ->
                            Text("[${entry.timestamp}] ${entry.event}")
                        }
                    }
                }
            }
        }
    }
}

/**
 * Callbacks take the owner package: null edits the button's own actions, a package name edits
 * the override used while that app is in the foreground.
 */
@Composable
private fun ButtonCard(
    button: ButtonDefinition,
    rule: ButtonRule,
    launchableApps: List<LaunchableApp>,
    onAction: (String?, Boolean, KeyAction) -> Unit,
    onAppLaunch: (String?, Boolean, String) -> Unit,
    onAddAppOverride: (String) -> Unit,
    onRemoveAppOverride: (String) -> Unit,
    onRemapEnabled: (Boolean) -> Unit,
) {
    val hasOverride = rule.overridesStock()
    val supportsLongPress = button.value !in SINGLE_EVENT_BUTTON_KEYS
    // A switched-off remap is not applied, so its incomplete settings are not an error.
    val appSelectionMissing = hasOverride &&
            (listOf(rule.actions) + rule.appOverrides.map(AppOverride::actions)).any {
                it.appMissing(false) || (supportsLongPress && it.appMissing(true))
            }
    var showAddOverridePicker by remember { mutableStateOf(false) }
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (appSelectionMissing) {
                MaterialTheme.colorScheme.error.copy(alpha = 0.6f)
            } else if (hasOverride) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
            contentColor = if (appSelectionMissing) {
                MaterialTheme.colorScheme.onError
            } else if (hasOverride) {
                MaterialTheme.colorScheme.onPrimary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        ),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(button.title, style = MaterialTheme.typography.titleLarge)
                    Text(
                        "OEM: ${button.oemName} · value 0x${button.value.toString(16)}",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                Text("Переназначить", Modifier.padding(end = 8.dp))
                HavalSwitch(checked = hasOverride, onCheckedChange = onRemapEnabled)
            }
            if (!hasOverride) return@Column

            Text(
                if (supportsLongPress) {
                    "Штатная функция кнопки отключена для обоих видов нажатия. " +
                            "Чтобы вернуть её, выключите переназначение."
                } else {
                    "Штатная функция кнопки отключена. Чтобы вернуть её, выключите переназначение."
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            PressActionsEditor(
                actions = rule.actions,
                supportsLongPress = supportsLongPress,
                launchableApps = launchableApps,
                onAction = { long, action -> onAction(null, long, action) },
                onAppLaunch = { long, packageName -> onAppLaunch(null, long, packageName) },
            )
            if (!supportsLongPress) {
                Text("Для этой кнопки доступно только SINGLE-событие")
            }
            rule.appOverrides.forEach { override ->
                AppOverrideCard(
                    override = override,
                    supportsLongPress = supportsLongPress,
                    launchableApps = launchableApps,
                    onAction = { long, action -> onAction(override.packageName, long, action) },
                    onAppLaunch = { long, packageName ->
                        onAppLaunch(override.packageName, long, packageName)
                    },
                    onRemove = { onRemoveAppOverride(override.packageName) },
                )
            }
            OutlinedButton(
                onClick = { showAddOverridePicker = true }, colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.tertiary,
                    contentColor = MaterialTheme.colorScheme.onTertiary,
                )
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = null
                )
                Spacer(Modifier.width(4.dp))
                Text("Добавить переназначение для приложения")
            }
        }
    }
    if (showAddOverridePicker) {
        AppPickerDialog(
            title = "Действия, когда на экране приложение",
            selectedPackage = null,
            apps = launchableApps.filter { rule.appOverride(it.packageName) == null },
            onSelected = { packageName ->
                showAddOverridePicker = false
                onAddAppOverride(packageName)
            },
            onDismiss = { showAddOverridePicker = false },
        )
    }
}

@Composable
private fun AppOverrideCard(
    override: AppOverride,
    supportsLongPress: Boolean,
    launchableApps: List<LaunchableApp>,
    onAction: (Boolean, KeyAction) -> Unit,
    onAppLaunch: (Boolean, String) -> Unit,
    onRemove: () -> Unit,
) {
    val appLabel = launchableApps.firstOrNull { it.packageName == override.packageName }?.label
        ?: override.packageName
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Когда на экране: $appLabel", style = MaterialTheme.typography.titleMedium)
                    Text(
                        override.packageName,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(
                    onClick = onRemove, colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error.copy(alpha = 0.7f),
                        contentColor = MaterialTheme.colorScheme.onTertiary,
                    )
                ) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = null
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("Удалить")
                }
            }
            PressActionsEditor(
                actions = override.actions,
                supportsLongPress = supportsLongPress,
                launchableApps = launchableApps,
                onAction = onAction,
                onAppLaunch = onAppLaunch,
            )
        }
    }
}

/**
 * Short/long action pickers. «Запуск приложения» сохраняется только вместе с выбранным
 * приложением: до выбора в пикере действие не меняется, а закрытие пикера оставляет прежнее значение.
 */
@Composable
private fun PressActionsEditor(
    actions: PressActions,
    supportsLongPress: Boolean,
    launchableApps: List<LaunchableApp>,
    onAction: (Boolean, KeyAction) -> Unit,
    onAppLaunch: (Boolean, String) -> Unit,
) {
    // Press type (true = long) whose app is being picked; null while the picker is closed.
    var appPickerFor by remember { mutableStateOf<Boolean?>(null) }
    val selectAction = { long: Boolean, action: KeyAction ->
        if (action.requiresAppSelection()) appPickerFor = long else onAction(long, action)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ActionDropdown("Короткое:", actions.shortAction) { selectAction(false, it) }
        if (supportsLongPress) {
            ActionDropdown("Длинное:", actions.longAction) { selectAction(true, it) }
        }
    }
    val pressTypes = if (supportsLongPress) listOf(false, true) else listOf(false)
    pressTypes.filter { actions.action(it).requiresAppSelection() }.forEach { long ->
        val pressName = if (long) "длинного" else "короткого"
        if (actions.appMissing(long)) {
            Text(
                "Требуется выбрать приложение для $pressName нажатия!",
                color = MaterialTheme.colorScheme.onError,
            )
        }
        AppSelector(
            label = "Приложение для $pressName",
            selectedPackage = actions.appPackage(long),
            apps = launchableApps,
            onClick = { appPickerFor = long },
        )
    }
    appPickerFor?.let { long ->
        AppPickerDialog(
            title = if (long) "Приложение для длинного нажатия" else "Приложение для короткого нажатия",
            selectedPackage = if (actions.action(long).requiresAppSelection()) actions.appPackage(
                long
            ) else null,
            apps = launchableApps,
            onSelected = { packageName ->
                appPickerFor = null
                onAppLaunch(long, packageName)
            },
            onDismiss = { appPickerFor = null },
        )
    }
}

@Composable
private fun AuthorInfoBlock() {
    val text = buildAnnotatedString {
        append("Автор: Anton111111 (")
        withLink(LinkAnnotation.Url("https://t.me/TheManFromSaturn")) {
            withStyle(
                SpanStyle(
                    color = MaterialTheme.colorScheme.tertiary,
                    textDecoration = TextDecoration.Underline,
                ),
            ) {
                append("@TheManFromSaturn")
            }
        }
        append(") ")
        withLink(LinkAnnotation.Url("https://github.com/Anton111111")) {
            withStyle(
                SpanStyle(
                    color = MaterialTheme.colorScheme.tertiary,
                    textDecoration = TextDecoration.Underline,
                ),
            ) {
                append("https://github.com/Anton111111")
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurfaceVariant),
        )
        Text(
            text = "Приложение разработано для бесплатного распростарнения.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = "Коммерческое использование и платная установка запрещена!",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun AppSelector(
    label: String,
    selectedPackage: String?,
    apps: List<LaunchableApp>,
    onClick: () -> Unit,
) {
    val selectedTitle = apps.firstOrNull { it.packageName == selectedPackage }?.label
        ?: selectedPackage
        ?: "Не выбрано"
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(label, color = HavalColorAccentCyan)
        OutlinedButton(onClick = onClick) {
            Text(selectedTitle)
        }
    }
}

private val AppPickerVerticalMargin = 24.dp
private val AppPickerMaxWidth = 640.dp

@Composable
private fun AppPickerDialog(
    title: String,
    selectedPackage: String?,
    apps: List<LaunchableApp>,
    onSelected: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        AppPickerLayout(
            title = title,
            selectedPackage = selectedPackage,
            apps = apps,
            onSelected = onSelected,
            onDismiss = onDismiss,
        )
    }
}

/** The picker's on-screen layout, kept separate from [Dialog] so it can be previewed as-is. */
@Composable
private fun AppPickerLayout(
    title: String,
    selectedPackage: String?,
    apps: List<LaunchableApp>,
    onSelected: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            // The dialog window covers the screen, so taps around the card dismiss it here.
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            )
            .padding(
                top = AppPickerVerticalMargin,
                bottom = AppPickerVerticalMargin,
                start = 24.dp,
                end = 24.dp,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier
                .widthIn(max = AppPickerMaxWidth)
                .fillMaxWidth()
                // Swallow taps on the card so they don't reach the dismissing backdrop.
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
        ) {
            Column(Modifier.padding(top = 24.dp, bottom = 8.dp)) {
                Text(
                    title,
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.padding(horizontal = 24.dp),
                )
                Spacer(Modifier.height(12.dp))
                if (apps.isEmpty()) {
                    Text(
                        "Не найдено приложений, которые можно запустить",
                        modifier = Modifier.padding(horizontal = 24.dp),
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f, fill = false),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                    ) {
                        items(apps, key = LaunchableApp::packageName) { app ->
                            AppPickerRow(
                                app = app,
                                selected = app.packageName == selectedPackage,
                                onClick = { onSelected(app.packageName) },
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = HavalColorAccentSoft,
                        )
                    ) { Text("Отмена") }
                }
            }
        }
    }
}

@Composable
private fun AppPickerRow(
    app: LaunchableApp,
    selected: Boolean,
    onClick: () -> Unit,
) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Text(
                if (selected) "✓ ${app.label}" else app.label,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onPrimary,
            )
            Text(
                app.packageName,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Gap kept free above the action menu: the head unit's status bar is not reported as a system
 * inset, so a menu reaching the top of the screen lets taps on its first rows hit the status bar.
 */
private val ActionMenuTopMargin = 72.dp

/** Matches the window margin Material 3 keeps below a dropdown menu. */
private val ActionMenuBottomMargin = 48.dp

@Composable
private fun RowScope.ActionDropdown(
    label: String,
    selected: KeyAction,
    onSelected: (KeyAction) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    var anchorBounds by remember { mutableStateOf(Rect.Zero) }
    val windowHeight = LocalWindowInfo.current.containerSize.height
    val density = LocalDensity.current
    // The menu may sit below or above its button; cap its height so it fits in the larger gap
    // without reaching the status bar. Longer lists scroll inside the menu.
    val menuMaxHeight = with(density) {
        val below = windowHeight - anchorBounds.bottom - ActionMenuBottomMargin.toPx()
        val above = anchorBounds.top - ActionMenuTopMargin.toPx()
        maxOf(below, above, 0f).toDp()
    }
    Column(Modifier.weight(1f)) {
        Row(
            modifier = Modifier.onGloballyPositioned { anchorBounds = it.boundsInWindow() },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(label, color = HavalColorAccentCyan)
            TextButton(
                onClick = { expanded = true },
                colors = ButtonDefaults.textButtonColors(
                    contentColor = HavalColorAccentSoft
                )
            ) {
                Text(selected.title)
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.Default.ChevronRight,
                    contentDescription = null
                )
            }
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.heightIn(max = menuMaxHeight),
        ) {
            KeyAction.entries.forEach { action ->
                DropdownMenuItem(
                    text = { Text(action.title) },
                    onClick = {
                        expanded = false
                        onSelected(action)
                    },
                )
            }
        }
    }
}


@Preview(name = "KeyMapper landscape", showBackground = true, widthDp = 960, heightDp = 1960)
@Composable
private fun KeyMapperScreenPreview() {
    val previewButtons = listOf(
        ButtonDefinition(0x78, "K_NEXT", "Следующий трек"),
        ButtonDefinition(0x79, "K_PREV", "Предыдущий трек"),
        ButtonDefinition(0x51, "KEY_VOL_UP", "Громкость +"),
        ButtonDefinition(0x52, "KEY_VOL_DOWN", "Громкость -"),
        ButtonDefinition(0x21, "KEY_MODE", "MODE"),
        ButtonDefinition(0x13, "K_KNOB_UP", "Крутилка +"),
    )
    val previewRules = mapOf(
        0x78 to ButtonRule(
            value = 0x78,
            enabled = true,
            actions = PressActions(
                shortAction = KeyAction.MEDIA_NEXT,
                longAction = KeyAction.MEDIA_PLAY,
            ),
            appOverrides = listOf(
                AppOverride(
                    packageName = "ru.yandex.yandexnavi",
                    actions = PressActions(
                        shortAction = KeyAction.APP_LAUNCH,
                        shortAppPackage = "ru.yandex.yandexmaps",
                    ),
                ),
            ),
        ),
        0x51 to ButtonRule(
            value = 0x51,
            enabled = true,
            actions = PressActions(
                shortAction = KeyAction.APP_LAUNCH,
                shortAppPackage = "ru.yandex.yandexmaps",
            ),
        ),
        0x52 to ButtonRule(
            value = 0x52,
            enabled = true,
            actions = PressActions(shortAction = KeyAction.MEDIA_PREVIOUS),
        ),
        0x13 to ButtonRule(
            value = 0x13,
            enabled = true,
            actions = PressActions(shortAction = KeyAction.MEDIA_VOLUME_UP),
        ),
        0x21 to ButtonRule(
            value = 0x21,
            enabled = true,
            actions = PressActions(shortAction = KeyAction.APP_LAUNCH),
        ),
    )
    val previewApps = listOf(
        LaunchableApp("ru.yandex.yandexmaps", "Яндекс Карты"),
        LaunchableApp("ru.yandex.yandexnavi", "Яндекс Навигатор"),
        LaunchableApp("com.google.android.apps.maps", "Google Maps"),
    )
    val previewState = MapperUiState(
        definitions = previewButtons,
        launchableApps = previewApps,
        settings = com.anton111111.haval.m6.keymapper.data.MapperSettings(
            serviceEnabled = true,
            rules = previewRules,
        ),
        status = "Переназначение активно; фильтруется кнопок: 2",
        lastCrash = "Поток: main\njava.lang.IllegalStateException: Preview sample",
        loading = false,
    )

    HavalM6Theme {
        KeyMapperContent(
            state = previewState,
            serviceLogs = listOf(
                ServiceLogEntry("12:00:00.100", "Кнопка MODE нажата: события нет"),
                ServiceLogEntry(
                    "12:00:01.540",
                    "Кнопка Громкость + (короткое): выполнено Медиа: следующий трек"
                ),
            ),
            onSetServiceEnabled = {},
            quietMode = false,
            onSetQuietMode = {},
            onRestoreStockKeys = {},
            onSetAction = { _, _, _, _ -> },
            onSetAppLaunch = { _, _, _, _ -> },
            onAddAppOverride = { _, _ -> },
            onRemoveAppOverride = { _, _ -> },
            onSetRemapEnabled = { _, _ -> },
            onClearLastCrash = {},
            onShareCrash = {},
            onSaveCrash = {},
            onSetServiceLogCaptureEnabled = {},
            onClearServiceLog = {},
            onShareServiceLog = {},
            serviceLogCaptureEnabled = false,
        )
    }

}

@Preview(name = "Service log dialog", showBackground = true, widthDp = 960, heightDp = 540)
@Composable
private fun ServiceLogDialogPreview() {
    HavalM6Theme {
        ServiceLogDialog(
            logs = listOf(
                ServiceLogEntry("12:00:00.100", "Service status updated"),
                ServiceLogEntry(
                    "12:00:01.540",
                    "Button MODE pressed: no event (no remap)"
                ),
                ServiceLogEntry(
                    "12:00:03.220",
                    "Button Volume+ (short press): executed MEDIA_NEXT"
                ),
            ),
            captureEnabled = true,
            onToggleCapture = {},
            onClear = {},
            onShare = {},
            onClose = {},
        )
    }
}

@Preview(name = "App picker dialog", showBackground = true, widthDp = 960, heightDp = 540)
@Composable
private fun AppPickerDialogPreview() {
    val apps = listOf(
        LaunchableApp("ru.yandex.yandexmaps", "Яндекс Карты"),
        LaunchableApp("ru.yandex.yandexnavi", "Яндекс Навигатор"),
        LaunchableApp("com.google.android.apps.maps", "Google Maps"),
        LaunchableApp("ru.yandex.music", "Яндекс Музыка"),
        LaunchableApp("com.spotify.music", "Spotify"),
        LaunchableApp("com.android.settings", "Настройки"),
        LaunchableApp("com.android.chrome", "Chrome"),
        LaunchableApp("com.google.android.youtube", "YouTube"),
    )
    HavalM6Theme {
        // Dimmed backdrop stands in for the dialog scrim; the layout is the same one shown on device.
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.6f))
        ) {
            AppPickerLayout(
                title = "Приложение для короткого нажатия",
                selectedPackage = "ru.yandex.yandexnavi",
                apps = apps,
                onSelected = {},
                onDismiss = {},
            )
        }
    }
}

@Preview(name = "App picker dialog (empty)", showBackground = true, widthDp = 960, heightDp = 540)
@Composable
private fun AppPickerDialogEmptyPreview() {
    HavalM6Theme {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.6f))
        ) {
            AppPickerLayout(
                title = "Действия, когда на экране приложение",
                selectedPackage = null,
                apps = emptyList(),
                onSelected = {},
                onDismiss = {},
            )
        }
    }
}
