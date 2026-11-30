package app.veltrix.simulation

import android.Manifest
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import java.math.BigDecimal
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class Route(val name: String, val item: String? = null)

class MainActivity : FragmentActivity() {
    private val model: WalletModel by viewModels()
    private var unlocked by mutableStateOf(false)
    private var backgroundAt: Long? = null
    private var link by mutableStateOf<Route?>(null)
    private var scanned by mutableStateOf<String?>(null)
    private var pendingImport by mutableStateOf<Uri?>(null)
    private val scanner = registerForActivityResult(ScanContract()) { scanned = it.contents }
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    private val export = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val ledger = model.ledger.value
        if (uri != null && ledger != null) lifecycleScope.launch {
            runCatching { withContext(Dispatchers.IO) {
                requireNotNull(contentResolver.openOutputStream(uri)).use { it.write(exportLedger(ledger)) }
            } }.onFailure { model.message.value = "backup" }.onSuccess { model.message.value = "exported" }
        }
    }
    private val openBackup = registerForActivityResult(ActivityResultContracts.OpenDocument()) { pendingImport = it }
    private val photo = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) lifecycleScope.launch {
            runCatching { withContext(Dispatchers.IO) { decodePhoto(uri) } }
                .onSuccess { scanned = it }.onFailure { model.message.value = "qrPhoto" }
        }
    }

    private val authenticators = BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        readRoute(intent)
        setContent { MainContent() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        readRoute(intent)
    }

    override fun onStop() {
        super.onStop()
        backgroundAt = SystemClock.elapsedRealtime()
    }

    override fun onStart() {
        super.onStart()
        if (backgroundAt?.let { SystemClock.elapsedRealtime() - it >= 15_000 } == true) unlocked = false
    }

    private fun readRoute(intent: Intent) {
        val route = intent.getStringExtra("route") ?: return
        if (route in setOf("home", "markets", "earn", "wrappedWeek", "wrappedMonth")) link = Route(route)
        if (route == "activity") {
            val record = intent.getStringExtra("record")?.takeIf { it.length == 36 }
            if (record != null) link = Route(route, record)
        }
    }

    private fun decodePhoto(uri: Uri): String {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        requireNotNull(contentResolver.openInputStream(uri)).use { BitmapFactory.decodeStream(it, null, options) }
        options.inJustDecodeBounds = false
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize.coerceAtLeast(1) > 2_048) {
            options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
        }
        val bitmap = requireNotNull(requireNotNull(contentResolver.openInputStream(uri)).use { BitmapFactory.decodeStream(it, null, options) })
        try {
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            return QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(bitmap.width, bitmap.height, pixels)))).text
        } finally { bitmap.recycle() }
    }

    private fun authenticate(ui: WalletUi, completion: () -> Unit) {
        if (BiometricManager.from(this).canAuthenticate(authenticators) != BiometricManager.BIOMETRIC_SUCCESS) {
            model.message.value = "security"
            return
        }
        BiometricPrompt(this, ContextCompat.getMainExecutor(this), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { completion() }
        }).authenticate(BiometricPrompt.PromptInfo.Builder()
            .setTitle(ui.t("Unlock VELTRIX", "Разблокировать VELTRIX")).setAllowedAuthenticators(authenticators).build())
    }

    @Composable private fun MainContent() {
        val prefs by model.preferences.collectAsState()
        val ledger by model.ledger.collectAsState()
        val quotes by model.quotes.collectAsState()
        val rates by model.rates.collectAsState()
        val busy by model.busy.collectAsState()
        val message by model.message.collectAsState()
        val settings = prefs ?: Preferences()
        val systemDark = androidx.compose.foundation.isSystemInDarkTheme()
        val light = settings.theme == "light" || settings.theme == "system" && !systemDark
        val dark = settings.theme == "dark" || settings.theme == "system" && systemDark
        val baseScheme = when {
            light -> lightColorScheme(primary = Color(0xFF1756C6), background = Color.White, surface = Color(0xFFF2F2F5), surfaceVariant = Color(0xFFE8E8EC))
            dark -> darkColorScheme(primary = Color(0xFF77A4FF), background = Color.Black, surface = Color(0xFF19191B), surfaceVariant = Color(0xFF242426))
            else -> darkColorScheme(primary = Color(0xFF91B8FF), background = Color(0xFF0F111B), surface = Color(0xFF191D2B), surfaceVariant = Color(0xFF242938))
        }
        val selection = if (light) Color(0xFFDCE8FA) else Color(0xFF263857)
        val selectionInk = if (light) Color(0xFF143262) else Color(0xFFD8E6FF)
        val colorScheme = baseScheme.copy(primaryContainer = selection, onPrimaryContainer = selectionInk,
            secondary = baseScheme.primary, secondaryContainer = selection, onSecondaryContainer = selectionInk,
            tertiary = baseScheme.primary, tertiaryContainer = selection, onTertiaryContainer = selectionInk,
            surfaceTint = baseScheme.primary, outline = if (light) Color(0xFF737A88) else Color(0xFF8F9CB1),
            outlineVariant = if (light) Color(0xFFD5DAE3) else Color(0xFF323A4B))
        SideEffect {
            androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = light
            androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightNavigationBars = light
        }
        MaterialTheme(colorScheme = colorScheme) {
            val state = ledger
            if (state == null || prefs == null) {
                Box(Modifier.fillMaxSize().background(colorScheme.background), contentAlignment = Alignment.Center) {
                    if (message == "storage") Text(translate(settings.language, "Local storage unavailable", "Локальное хранилище недоступно"))
                    else CircularProgressIndicator()
                }
                return@MaterialTheme
            }
            val ui = WalletUi(settings, state, quotes, rates, model, busy)
            val allowed = !settings.lock || unlocked
            var stack by remember { mutableStateOf(listOf(Route("home"))) }
            val current = stack.last()
            val open: (Route) -> Unit = { stack = stack + it }
            val back: () -> Unit = { if (stack.size > 1) stack = stack.dropLast(1) }
            val snackbar = remember { SnackbarHostState() }
            var scanMenu by remember { mutableStateOf(false) }
            val refreshing by model.refreshing.collectAsState()
            val marketUnavailable by model.marketUnavailable.collectAsState()
            LaunchedEffect(allowed) {
                while (allowed) { delay(65_000); if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) model.refresh() }
            }
            LaunchedEffect(link, allowed) { if (allowed && link != null) { stack = listOf(Route("home"), requireNotNull(link)).distinct(); link = null } }
            LaunchedEffect(scanned, allowed) { if (allowed && scanned != null) { open(Route("scanned", scanned)); scanned = null } }
            LaunchedEffect(message) {
                val text = when (message) {
                    "operation" -> ui.t("Check amount, balance and current quote", "Проверьте сумму, остаток и текущую цену")
                    "security" -> ui.t("Set a screen lock in Android settings", "Настройте блокировку в Android")
                    "storage" -> ui.t("Local storage unavailable", "Локальное хранилище недоступно")
                    "backup" -> ui.t("Could not read or write backup", "Не удалось прочитать или записать копию")
                    "exported" -> ui.t("Backup exported", "Резервная копия сохранена")
                    "qrPhoto" -> ui.t("No QR code found in the image", "QR-код на изображении не найден")
                    else -> null
                }
                if (text != null) { model.message.value = null; snackbar.showSnackbar(text) }
            }
            BackHandler(allowed && stack.size > 1, onBack = back)
            val keyboard = WindowInsets.ime.getBottom(LocalDensity.current) > 0
            Scaffold(containerColor = colorScheme.background,
                snackbarHost = { SnackbarHost(snackbar) },
                bottomBar = {
                    if (allowed && current.name in listOf("home", "markets", "operations") && !keyboard) {
                        FloatingNavigation(ui, current.name) { route ->
                            if (route.name == "search") open(route) else stack = listOf(route)
                        }
                    }
                }
            ) { insets ->
                if (!allowed) {
                    WalletPage(Modifier.padding(insets), ui.t("VELTRIX locked", "VELTRIX заблокирован")) {
                        Button({ authenticate(ui) { unlocked = true } }) { Text(ui.t("Unlock", "Разблокировать")) }
                    }
                } else key(current, if (current.name in listOf("home", "markets", "settings")) null else state.selected) {
                    ScreenContent(Modifier.padding(insets).imePadding(), ui, current, open, back, { scanMenu = true },
                        refreshing, marketUnavailable,
                        enableLock = { authenticate(ui) { unlocked = true; model.set("lock", true) } },
                        requestNotifications = { if (Build.VERSION.SDK_INT >= 33) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS) },
                        exportBackup = { export.launch("VELTRIX.veltrix-backup.json") }, importBackup = { openBackup.launch(arrayOf("application/json", "application/octet-stream")) })
                }
            }
            if (allowed && scanMenu) AlertDialog(onDismissRequest = { scanMenu = false }, title = { Text(ui.t("QR code", "QR-код")) },
                confirmButton = { TextButton({
                    scanMenu = false
                    scanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                        .setPrompt(ui.t("Scan QR code", "Сканировать QR-код")).setBeepEnabled(false).setOrientationLocked(true))
                }) { Text(ui.t("Camera", "Камера")) } },
                dismissButton = { TextButton({ scanMenu = false; photo.launch("image/*") }) { Text(ui.t("Photo", "Фото")) } })
            if (allowed && pendingImport != null) AlertDialog(onDismissRequest = { pendingImport = null },
                title = { Text(ui.t("Restore backup?", "Восстановить резервную копию?")) },
                text = { Text(ui.t("This replaces portfolios and operations on this device.", "Портфели и операции на этом устройстве будут заменены.")) },
                confirmButton = { TextButton({
                    val uri = pendingImport ?: return@TextButton
                    pendingImport = null
                    lifecycleScope.launch {
                        runCatching { withContext(Dispatchers.IO) {
                            val bytes = requireNotNull(contentResolver.openInputStream(uri)).use { stream ->
                                val output = java.io.ByteArrayOutputStream()
                                val buffer = ByteArray(8192)
                                while (true) {
                                    val count = stream.read(buffer)
                                    if (count == -1) break
                                    require(output.size() + count <= backupMaxBytes)
                                    output.write(buffer, 0, count)
                                }
                                output.toByteArray()
                            }
                            importLedger(bytes)
                        } }.onSuccess { restored -> model.change({ stack = listOf(Route("home")) }, notify = false) { _, _, _ -> restored } }
                            .onFailure { model.message.value = "backup" }
                    }
                }) { Text(ui.t("Restore", "Восстановить")) } },
                dismissButton = { TextButton({ pendingImport = null }) { Text(ui.t("Cancel", "Отмена")) } })
        }
    }
}

class WalletUi(val prefs: Preferences, val ledger: Ledger, val quotes: Map<String, Quote>, val rates: Map<String, BigDecimal>,
               val model: WalletModel, val busy: Boolean) {
    val portfolio get() = ledger.active
    val prices = quotes.mapValues { it.value.price }
    fun t(en: String, ru: String) = translate(prefs.language, en, ru)
    fun amount(value: BigDecimal?, private: Boolean = true): String = if (private && prefs.hidden) "••••" else
        money(value, prefs.currency, prefs.language, if (prefs.currency == "USD") BigDecimal.ONE else rates[prefs.currency])
    fun entry(entry: Entry) = operation(prefs.language, entry.type)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable fun WalletPage(modifier: Modifier, title: String, back: (() -> Unit)? = null,
                           action: @Composable RowScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            if (back != null) IconButton(back) { Icon(Icons.Outlined.ArrowBack, translate("system", "Back", "Назад")) }
            Text(title, Modifier.weight(1f).basicMarquee(), style = MaterialTheme.typography.titleLarge, maxLines = 1)
            action()
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 22.dp)) {
            item { Column(verticalArrangement = Arrangement.spacedBy(12.dp), content = content) }
        }
    }
}

@Composable fun LedgerAmount(text: String, modifier: Modifier = Modifier) = Text(text, modifier, fontFamily = FontFamily.Monospace,
    style = MaterialTheme.typography.headlineLarge, maxLines = 1, fontSize = if (text.length > 15) 20.sp else 34.sp)

@Composable fun SurfacePanel(content: @Composable ColumnScope.() -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@Composable fun ActionRow(label: String, icon: ImageVector, subtitle: String? = null, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface) {
        Row(Modifier.fillMaxWidth().heightIn(min = 51.dp).padding(horizontal = 13.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(icon, null, Modifier.size(21.dp))
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            if (subtitle != null) Text(subtitle, maxLines = 1, style = MaterialTheme.typography.labelMedium)
            Icon(Icons.Outlined.ChevronRight, null, Modifier.size(18.dp))
        }
    }
}

@Composable private fun FloatingNavigation(ui: WalletUi, selected: String, open: (Route) -> Unit) {
    val haptic = LocalHapticFeedback.current
    val tabs = listOf(Triple("home", Icons.Outlined.Home, ui.t("Home", "Главная")),
        Triple("markets", Icons.Outlined.TrendingUp, ui.t("Markets", "Рынок")),
        Triple("operations", Icons.Outlined.SwapHoriz, ui.t("Operations", "Операции")))
    Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
        Row(Modifier.widthIn(max = 465.dp), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Surface(modifier = Modifier.weight(1f), shape = RoundedCornerShape(32.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.93f), tonalElevation = 2.dp) {
                Row(Modifier.padding(4.dp)) {
                    for ((tab, icon, label) in tabs) {
                        Surface(modifier = Modifier.weight(1f), shape = CircleShape,
                            color = if (tab == selected) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent) {
                            IconButton({ if (selected != tab) { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); open(Route(tab)) } }) {
                                Icon(icon, label)
                            }
                        }
                    }
                }
            }
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surface.copy(alpha = 0.93f), tonalElevation = 2.dp) {
                IconButton({ open(Route("search")) }, Modifier.size(56.dp)) { Icon(Icons.Outlined.Search, ui.t("Search", "Поиск")) }
            }
        }
    }
}
