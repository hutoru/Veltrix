package app.veltrix.simulation

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable fun ScreenContent(modifier: Modifier, ui: WalletUi, route: Route, open: (Route) -> Unit, back: () -> Unit,
                              scan: () -> Unit, refreshing: Boolean, marketUnavailable: Boolean, enableLock: () -> Unit,
                              requestNotifications: () -> Unit, exportBackup: () -> Unit, importBackup: () -> Unit) {
    when (route.name) {
        "home" -> Home(modifier, ui, open, scan)
        "markets", "search" -> Markets(modifier, ui, open, if (route.name == "search") back else null, refreshing, marketUnavailable)
        "asset" -> MarketAsset(modifier, ui, assetById.getValue(requireNotNull(route.item)), open, back)
        "compare" -> TokenCompare(modifier, ui, back)
        "operations" -> Operations(modifier, ui, open, scan)
        "buy", "sell", "swap", "send", "receive", "deposit" -> Trade(modifier, ui, route, back)
        "activity", "adjustments", "orders" -> ActivityPage(modifier, ui, route, open, back)
        "earn" -> Earn(modifier, ui, back)
        "cards" -> Cards(modifier, ui, back, open)
        "card" -> CardDetail(modifier, ui, requireNotNull(route.item), back)
        "request" -> ReceiveQr(modifier, ui, back)
        "scanned" -> PayQr(modifier, ui, route.item.orEmpty(), back)
        "profile" -> Profile(modifier, ui, open, back)
        "settings" -> Settings(modifier, ui, open, back, enableLock, requestNotifications, exportBackup, importBackup)
        "icons" -> AppIcons(modifier, ui, back)
        "portfolio" -> NewPortfolio(modifier, ui, back)
        "adjustCash", "adjustAsset" -> Adjustment(modifier, ui, route.name == "adjustCash", back)
        "wrappedWeek", "wrappedMonth", "analytics" -> Analytics(modifier, ui, if (route.name == "wrappedMonth") 30 else 7, back)
    }
}

@Composable private fun Home(modifier: Modifier, ui: WalletUi, open: (Route) -> Unit, scan: () -> Unit) {
    val portfolio = ui.portfolio
    val portfolios = ui.ledger.portfolios
    val index = portfolios.indexOfFirst { it.id == portfolio.id }
    val haptic = LocalHapticFeedback.current
    var drag by remember { mutableFloatStateOf(0f) }
    val offset by animateFloatAsState(drag.coerceIn(-46f, 46f), label = "portfolio offset")
    var holdingsFilter by remember { mutableStateOf("") }
    var favoritesOnly by remember { mutableStateOf(false) }
    val recap = remember(portfolio) { portfolio.recap(365, System.currentTimeMillis()) }
    WalletPage(modifier, "VELTRIX", action = {
        IconButton(scan) { Icon(Icons.Outlined.QrCodeScanner, ui.t("Scan QR code", "Сканировать QR-код")) }
        IconButton({ open(Route("profile")) }) { Icon(Icons.Outlined.AccountCircle, ui.t("Profile", "Профиль")) }
    }) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            PortfolioMenu(ui, open)
            Spacer(Modifier.weight(1f))
            IconButton({ ui.model.set("hidden", !ui.prefs.hidden) }) {
                Icon(if (ui.prefs.hidden) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, ui.t("Show or hide balance", "Показать или скрыть баланс"))
            }
        }
        Column(Modifier.fillMaxWidth().pointerInput(portfolios.map(Portfolio::id), index) {
            if (portfolios.size > 1) detectHorizontalDragGestures(
                onDragCancel = { drag = 0f }, onDragEnd = {
                    val target = index + if (drag < -58f) 1 else if (drag > 58f) -1 else 0
                    if (target != index && target in portfolios.indices) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        ui.model.select(portfolios[target].id)
                    }
                    drag = 0f
                }, onHorizontalDrag = { _, amount -> drag += amount })
        }.offset { IntOffset(offset.roundToInt(), 0) }) {
            AnimatedContent(ui.amount(portfolio.value(ui.prices)), label = "portfolio balance") { LedgerAmount(it) }
            val changeColor = when (recap.profit?.signum()) {
                -1 -> MaterialTheme.colorScheme.error
                1 -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            Text(if (ui.prefs.hidden) "••••" else "${ui.amount(recap.profit)}  ${percent(recap.percent, ui.prefs.language)}",
                color = changeColor, style = MaterialTheme.typography.bodyMedium)
        }
        if (portfolios.size > 1) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)) {
                val first = (index - 3).coerceIn(0, (portfolios.size - 7).coerceAtLeast(0))
                for (page in portfolios.indices.drop(first).take(7)) Surface(Modifier.size(if (page == index) 11.dp else 4.dp, 4.dp),
                    shape = RoundedCornerShape(3.dp), color = if (page == index) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant) {}
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FilledTonalButton({ open(Route("send")) }, Modifier.weight(1f)) { Text(ui.t("Send", "Отправить")) }
            FilledTonalButton({ open(Route("deposit")) }, Modifier.weight(1f)) { Text(ui.t("Deposit", "Пополнить")) }
        }
        ActionRow(ui.t("Available cash", "Доступные средства"), Icons.Outlined.AccountBalanceWallet, ui.amount(portfolio.freeCash())) { open(Route("deposit")) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(!favoritesOnly, { favoritesOnly = false }, { Text(ui.t("Assets", "Активы")) })
            FilterChip(favoritesOnly, { favoritesOnly = true }, { Text(ui.t("Favorites", "Избранное")) })
            Spacer(Modifier.weight(1f))
            IconButton({ open(Route("adjustAsset")) }) { Icon(Icons.Outlined.Add, ui.t("Adjust holding", "Изменить позицию")) }
        }
        OutlinedTextField(holdingsFilter, { holdingsFilter = it }, Modifier.fillMaxWidth(), label = { Text(ui.t("Search holdings", "Поиск активов")) }, singleLine = true)
        val shown = assets.filter { coin -> (if (favoritesOnly) coin.id in ui.prefs.favorites else coin.id in portfolio.holdings) &&
            (coin.name.contains(holdingsFilter, true) || coin.ticker.contains(holdingsFilter, true)) }
            .sortedByDescending { (portfolio.holdings[it.id]?.units ?: BigDecimal.ZERO) * (ui.prices[it.id] ?: BigDecimal.ZERO) }
        if (shown.isEmpty()) Text(ui.t("No positions yet", "Пока нет позиций"), color = MaterialTheme.colorScheme.onSurfaceVariant)
        for (asset in shown) {
            val position = portfolio.holdings[asset.id]
            val value = position?.units?.let { ui.prices[asset.id]?.times(it) }
            ActionRow("${asset.ticker} · ${asset.name}", Icons.Outlined.Paid,
                if (position != null) ui.amount(value) else ui.amount(ui.prices[asset.id], false)) { open(Route("asset", asset.id)) }
        }
    }
}

@Composable private fun PortfolioMenu(ui: WalletUi, open: (Route) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton({ expanded = true }) {
            Text(ui.portfolio.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(Icons.Outlined.ExpandMore, null)
        }
        DropdownMenu(expanded, { expanded = false }) {
            for (item in ui.ledger.portfolios) DropdownMenuItem(text = { Text(item.name) }, onClick = {
                expanded = false; ui.model.select(item.id)
            }, leadingIcon = { if (item.id == ui.portfolio.id) Icon(Icons.Outlined.Check, null) })
            DropdownMenuItem(text = { Text(ui.t("New portfolio", "Новый портфель")) }, onClick = { expanded = false; open(Route("portfolio")) })
        }
    }
}

@Composable private fun Operations(modifier: Modifier, ui: WalletUi, open: (Route) -> Unit, scan: () -> Unit) {
    WalletPage(modifier, ui.t("Operations Center", "Центр операций")) {
        val actions = listOf(Triple("buy", Icons.Outlined.AddCircleOutline, ui.t("Buy", "Купить")),
            Triple("sell", Icons.Outlined.RemoveCircleOutline, ui.t("Sell", "Продать")),
            Triple("swap", Icons.Outlined.SwapHoriz, ui.t("Swap", "Обменять")),
            Triple("send", Icons.Outlined.Send, ui.t("Send", "Отправить")),
            Triple("receive", Icons.Outlined.CallReceived, ui.t("Receive", "Получить")),
            Triple("deposit", Icons.Outlined.AccountBalanceWallet, ui.t("Deposit", "Пополнить")),
            Triple("request", Icons.Outlined.QrCode, ui.t("Request by QR", "Запрос по QR")),
            Triple("orders", Icons.Outlined.Schedule, ui.t("Limit orders", "Лимитные ордера")),
            Triple("activity", Icons.Outlined.History, ui.t("Activity", "История")),
            Triple("analytics", Icons.Outlined.ShowChart, ui.t("Analytics", "Аналитика")),
            Triple("cards", Icons.Outlined.CreditCard, "Card Studio"), Triple("earn", Icons.Outlined.Savings, "VELTRIX Earn"))
        for ((route, icon, label) in actions) ActionRow(label, icon) { open(Route(route)) }
        ActionRow(ui.t("Scan QR code", "Сканировать QR-код"), Icons.Outlined.QrCodeScanner, onClick = scan)
    }
}

@Composable private fun Profile(modifier: Modifier, ui: WalletUi, open: (Route) -> Unit, back: () -> Unit) {
    WalletPage(modifier, ui.t("Profile", "Профиль"), back) {
        PortfolioMenu(ui, open)
        LedgerAmount(ui.amount(ui.portfolio.value(ui.prices)))
        ActionRow(ui.t("Analytics", "Аналитика"), Icons.Outlined.ShowChart) { open(Route("analytics")) }
        ActionRow(ui.t("Activity", "История"), Icons.Outlined.History) { open(Route("activity")) }
        ActionRow(ui.t("Settings", "Настройки"), Icons.Outlined.Settings) { open(Route("settings")) }
    }
}

@Composable private fun Settings(modifier: Modifier, ui: WalletUi, open: (Route) -> Unit, back: () -> Unit,
                                 enableLock: () -> Unit, requestNotifications: () -> Unit, exportBackup: () -> Unit, importBackup: () -> Unit) {
    val context = LocalContext.current
    WalletPage(modifier, ui.t("Settings", "Настройки"), back) {
        SurfacePanel {
            Dropdown(ui.t("Appearance", "Оформление"), ui.prefs.theme, listOf("midnight" to "Midnight Blue", "dark" to "Obsidian Black",
                "light" to ui.t("Light", "Светлая"), "system" to ui.t("System", "Системная"))) { ui.model.set("theme", it) }
            Dropdown(ui.t("Currency", "Валюта"), ui.prefs.currency, listOf("USD", "EUR", "RUB").map { it to it }) { ui.model.set("currency", it) }
            Dropdown(ui.t("Language", "Язык"), ui.prefs.language, listOf("system" to ui.t("System", "Системный"), "en" to "English", "ru" to "Русский")) { ui.model.set("language", it) }
        }
        ActionRow(ui.t("App icon", "Значок приложения"), Icons.Outlined.Apps) { open(Route("icons")) }
        SurfacePanel {
            SettingSwitch(ui.t("Device authentication", "Блокировка устройства"), ui.prefs.lock) { if (it) enableLock() else ui.model.set("lock", false) }
            SettingSwitch(ui.t("System notifications", "Системные уведомления"), ui.prefs.notifications) {
                ui.model.set("notifications", it); if (it) requestNotifications()
            }
            if (ui.prefs.notifications) TextButton(requestNotifications) { Text(ui.t("Allow system notifications", "Разрешить системные уведомления")) }
            SettingSwitch(ui.t("Hide amounts in notifications", "Скрывать суммы в уведомлениях"), ui.prefs.hideNotifications) { ui.model.set("hideNotifications", it) }
            SettingSwitch(ui.t("Hide widget amounts", "Скрывать суммы в виджетах"), ui.prefs.hideWidget) { ui.model.set("hideWidget", it) }
        }
        ActionRow(ui.t("Adjust cash", "Изменить остаток"), Icons.Outlined.Edit) { open(Route("adjustCash")) }
        ActionRow(ui.t("Adjust holdings", "Корректировка активов"), Icons.Outlined.Tune) { open(Route("adjustAsset")) }
        ActionRow(ui.t("Adjustment journal", "Журнал корректировок"), Icons.Outlined.ReceiptLong) { open(Route("adjustments")) }
        ActionRow(ui.t("Export backup", "Сохранить резервную копию"), Icons.Outlined.SaveAlt, onClick = exportBackup)
        ActionRow(ui.t("Restore backup", "Восстановить резервную копию"), Icons.Outlined.Restore, onClick = importBackup)
        ActionRow("VELTRIX News", Icons.Outlined.OpenInNew) {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://t.me/veltrixlarpwallet")))
        }
        Text("VELTRIX 10.1", style = MaterialTheme.typography.labelMedium)
    }
}

@Composable fun Dropdown(label: String, selected: String, options: List<Pair<String, String>>, choose: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        OutlinedButton({ expanded = true }, Modifier.fillMaxWidth()) {
            Text(label, Modifier.weight(1f)); Text(options.firstOrNull { it.first == selected }?.second ?: selected, maxLines = 1)
            Icon(Icons.Outlined.ExpandMore, null)
        }
        DropdownMenu(expanded, { expanded = false }) {
            for ((key, name) in options) DropdownMenuItem(text = { Text(name) }, onClick = { expanded = false; choose(key) })
        }
    }
}

@Composable private fun SettingSwitch(text: String, checked: Boolean, update: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked, update)
    }
}

private data class LauncherIcon(val key: String, val label: String, val drawable: Int)
private val launcherIcons = listOf(LauncherIcon("Obsidian", "Obsidian Black", R.drawable.icon_obsidian),
    LauncherIcon("White", "Pure White", R.drawable.icon_white), LauncherIcon("Midnight", "Midnight Blue", R.drawable.icon_midnight),
    LauncherIcon("Titanium", "Titanium", R.drawable.icon_titanium), LauncherIcon("Carbon", "Carbon", R.drawable.icon_carbon),
    LauncherIcon("Gold", "Royal Gold", R.drawable.icon_gold), LauncherIcon("Ocean", "Ocean Blue", R.drawable.icon_ocean),
    LauncherIcon("Mono", "Monochrome", R.drawable.icon_mono))

@Composable private fun AppIcons(modifier: Modifier, ui: WalletUi, back: () -> Unit) {
    val context = LocalContext.current
    WalletPage(modifier, ui.t("App icon", "Значок приложения"), back) {
        for (row in launcherIcons.chunked(2)) Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            for (icon in row) Surface(onClick = {
                val manager = context.packageManager
                fun component(key: String) = ComponentName(context.packageName, "${context.packageName}.Icon$key")
                manager.setComponentEnabledSetting(component(icon.key), PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
                launcherIcons.filterNot { it.key == icon.key }.forEach {
                    manager.setComponentEnabledSetting(component(it.key), PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
                }
                ui.model.set("icon", icon.key)
            }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(17.dp), color = MaterialTheme.colorScheme.surface) {
                Column(Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Image(painterResource(icon.drawable), icon.label, Modifier.size(58.dp).clip(RoundedCornerShape(14.dp)))
                    Text(icon.label, maxLines = 1, style = MaterialTheme.typography.labelMedium)
                    if (ui.prefs.icon == icon.key) Icon(Icons.Outlined.CheckCircle, ui.t("Selected", "Выбрано"), Modifier.size(18.dp))
                    else Spacer(Modifier.height(18.dp))
                }
            }
        }
    }
}

@Composable fun DecimalField(value: String, update: (String) -> Unit, title: String) = OutlinedTextField(value, update,
    Modifier.fillMaxWidth(), label = { Text(title) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))

@Composable private fun NewPortfolio(modifier: Modifier, ui: WalletUi, back: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var cash by remember { mutableStateOf("") }
    WalletPage(modifier, ui.t("New portfolio", "Новый портфель"), back) {
        OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text(ui.t("Name", "Название")) }, singleLine = true)
        DecimalField(cash, { cash = it }, ui.t("Starting cash (USD)", "Начальный остаток (USD)"))
        val initial = cash.amount() ?: if (cash.isBlank() || cash == "0") BigDecimal.ZERO else null
        Button({ ui.model.change(back, notify = false) { ledger, _, now ->
            val created = Portfolio(id(), name.trim(), requireNotNull(initial)).observe(emptyMap(), now, true)
            ledger.copy(portfolios = ledger.portfolios + created, selected = created.id)
        } }, enabled = name.isNotBlank() && initial != null && !ui.busy) { Text(ui.t("Create", "Создать")) }
    }
}

@Composable private fun Adjustment(modifier: Modifier, ui: WalletUi, cash: Boolean, back: () -> Unit) {
    var asset by remember { mutableStateOf("bitcoin") }
    var amount by remember { mutableStateOf("") }
    var basis by remember { mutableStateOf("") }
    WalletPage(modifier, if (cash) ui.t("Adjust cash", "Изменить остаток") else ui.t("Adjust holdings", "Корректировка активов"), back) {
        if (!cash) AssetDropdown(ui, asset) { asset = it }
        DecimalField(amount, { amount = it }, if (cash) ui.t("Balance (USD)", "Остаток (USD)") else ui.t("Units", "Количество"))
        if (!cash) DecimalField(basis, { basis = it }, ui.t("Average price (USD)", "Средняя цена (USD)"))
        val units = amount.amount() ?: if (amount == "0") BigDecimal.ZERO else null
        val average = basis.amount() ?: if (basis.isBlank() || basis == "0") BigDecimal.ZERO else null
        Button({ ui.model.change(back, notify = false) { state, prices, now ->
            val changed = if (cash) Settlement.adjustCash(state.active, requireNotNull(units), now, true)
            else Settlement.adjustAsset(state.active, asset, requireNotNull(units), requireNotNull(average), prices[asset], now)
            state.update(changed)
        } }, enabled = units != null && (cash || average != null) && !ui.busy) { Text(ui.t("Save adjustment", "Сохранить корректировку")) }
    }
}

@Composable fun AssetDropdown(ui: WalletUi, asset: String, choices: List<Asset> = assets, update: (String) -> Unit) =
    Dropdown(ui.t("Asset", "Актив"), asset, choices.map { it.id to "${it.ticker} · ${it.name}" }, update)
