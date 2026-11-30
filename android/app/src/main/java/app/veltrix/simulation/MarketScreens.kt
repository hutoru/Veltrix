package app.veltrix.simulation

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.text.DateFormat
import java.util.Date
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

@Composable fun Markets(modifier: Modifier, ui: WalletUi, open: (Route) -> Unit, back: (() -> Unit)?, refreshing: Boolean, unavailable: Boolean) {
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("crypto") }
    var sort by remember { mutableStateOf("cap") }
    var favorites by remember { mutableStateOf(false) }
    WalletPage(modifier, if (back == null) ui.t("Markets", "Рынок") else ui.t("Search", "Поиск"), back, action = {
        IconButton({ open(Route("compare")) }) { Icon(Icons.Outlined.QueryStats, ui.t("Token Compare", "Сравнение активов")) }
        IconButton(ui.model::refresh, enabled = !refreshing) { Icon(Icons.Outlined.Refresh, ui.t("Refresh", "Обновить")) }
    }) {
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text(ui.t("Search assets", "Поиск активов")) }, singleLine = true)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(filter == "crypto", { filter = "crypto" }, { Text(ui.t("Crypto", "Крипто")) })
            FilterChip(filter == "stocks", { filter = "stocks" }, { Text(ui.t("Tokenized", "Токенизированные")) })
            FilterChip(favorites, { favorites = !favorites }, { Icon(Icons.Outlined.Star, ui.t("Favorites", "Избранное"), Modifier.size(17.dp)) })
        }
        Dropdown(ui.t("Sort by", "Сортировка"), sort, listOf("cap" to ui.t("Market cap", "Капитализация"), "volume" to ui.t("Volume", "Объём"),
            "change" to ui.t("24h change", "Изменение 24 ч"), "name" to ui.t("Name", "Название"))) { sort = it }
        if (refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (unavailable) Text(ui.t("Live market source unavailable · saved quotes when available", "Рынок временно недоступен · показаны сохранённые котировки"),
            style = MaterialTheme.typography.labelMedium)
        val available = assets.filter { (back != null || it.tokenized == (filter == "stocks")) &&
            (!it.tokenized || ui.quotes[it.id] != null || ui.portfolio.holdings[it.id] != null) &&
            (!favorites || it.id in ui.prefs.favorites) && (it.name.contains(query, true) || it.ticker.contains(query, true)) }
        val shown = when (sort) {
            "name" -> available.sortedBy(Asset::name)
            "volume" -> available.sortedByDescending { ui.quotes[it.id]?.volume }
            "change" -> available.sortedByDescending { ui.quotes[it.id]?.change }
            else -> available.sortedByDescending { ui.quotes[it.id]?.cap }
        }
        if (shown.isEmpty()) Text(ui.t("No assets found", "Активы не найдены"))
        for (coin in shown) {
            val quote = ui.quotes[coin.id]
            ActionRow("${coin.ticker} · ${coin.name}", if (coin.id in ui.prefs.favorites) Icons.Outlined.Star else Icons.Outlined.Paid,
                ui.amount(quote?.price, false)) { open(Route("asset", coin.id)) }
        }
        Text(ui.t("Market data by CoinGecko", "Котировки CoinGecko"), style = MaterialTheme.typography.labelMedium)
    }
}

@Composable fun MarketAsset(modifier: Modifier, ui: WalletUi, asset: Asset, open: (Route) -> Unit, back: () -> Unit) {
    var days by remember { mutableIntStateOf(7) }
    val points by produceState(emptyList<Observation>(), asset, days) { value = ui.model.history(asset, days) }
    val quote = ui.quotes[asset.id]
    WalletPage(modifier, asset.name, back, action = {
        IconButton({ ui.model.favorite(asset.id) }) {
            Icon(if (asset.id in ui.prefs.favorites) Icons.Outlined.Star else Icons.Outlined.StarBorder, ui.t("Favorite", "В избранное"))
        }
    }) {
        LedgerAmount(ui.amount(quote?.price, false))
        Text("${asset.ticker} · ${percent(quote?.change, ui.prefs.language)}")
        RangeTabs(ui, days) { days = it }
        MarketChart(ui, listOf(ChartLine(asset.ticker, points))) { ui.amount(it, false) }
        SurfacePanel {
            InfoLine(ui.t("Market cap", "Капитализация"), ui.amount(quote?.cap, false))
            InfoLine(ui.t("24h volume", "Объём за 24 ч"), ui.amount(quote?.volume, false))
            val held = ui.portfolio.holdings[asset.id]
            if (held != null) InfoLine(ui.t("Unrealized P&L", "Нереализованная прибыль"), ui.amount(quote?.price?.let { it * held.units - held.basis }))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ open(Route("buy", asset.id)) }, Modifier.weight(1f)) { Text(ui.t("Buy", "Купить")) }
            FilledTonalButton({ open(Route("sell", asset.id)) }, Modifier.weight(1f)) { Text(ui.t("Sell", "Продать")) }
            OutlinedButton({ open(Route("swap", asset.id)) }, Modifier.weight(1f)) { Text(ui.t("Swap", "Обмен")) }
        }
        Text(ui.t("Market data by CoinGecko", "Котировки CoinGecko"), style = MaterialTheme.typography.labelMedium)
    }
}

@Composable private fun RangeTabs(ui: WalletUi, selected: Int, update: (Int) -> Unit) {
    val labels = listOf(1 to "24H", 7 to "7D", 30 to "1M", 90 to "3M", 365 to "1Y")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for ((days, label) in labels) FilterChip(selected == days, { update(days) }, {
            Text(if (ui.prefs.language == "ru") label.replace("H", "ч").replace("D", "д").replace("M", "м").replace("Y", "г") else label,
                maxLines = 1, style = MaterialTheme.typography.labelSmall)
        })
    }
}

data class ChartLine(val label: String, val points: List<Observation>, val volatility: BigDecimal? = null)

fun comparisonSeries(selected: List<Asset>, historical: Map<String, List<Observation>>, days: Int): List<ChartLine> {
    val available = selected.mapNotNull { asset -> historical[asset.id]?.takeIf { it.size >= 2 }?.let { asset to it } }
    val start = available.maxOfOrNull { it.second.first().time } ?: return emptyList()
    val end = available.minOfOrNull { it.second.last().time } ?: return emptyList()
    val interval = if (days == 1) 3_600_000 else if (days == 7) 21_600_000 else dayMillis
    return available.mapNotNull { (asset, history) ->
        val visible = history.filter { it.time in start..end }
        if (visible.size < 2) return@mapNotNull null
        val first = visible.first().value
        val buckets = visible.associate { it.time / interval to it.value.toDouble() }
        val returns = buckets.keys.sorted().mapNotNull { bucket ->
            buckets[bucket - 1]?.let { previous -> ln(buckets.getValue(bucket) / previous) }?.takeIf { it.isFinite() }
        }
        val volatility = if (returns.size < 2) null else {
            val mean = returns.average()
            (100 * sqrt(returns.sumOf { (it - mean) * (it - mean) } / (returns.size - 1))).toBigDecimal()
        }
        ChartLine(asset.ticker, visible.map { it.copy(value = (it.value - first).ratio(first) * 100.toBigDecimal()) }, volatility)
    }
}

@Composable fun TokenCompare(modifier: Modifier, ui: WalletUi, back: () -> Unit) {
    var selected by remember { mutableStateOf(assets.take(2)) }
    var days by remember { mutableIntStateOf(7) }
    var retry by remember { mutableIntStateOf(0) }
    val history by produceState<Map<String, List<Observation>>?>(null, selected, days, retry) {
        value = null
        value = coroutineScope { selected.map { asset -> async { asset.id to ui.model.history(asset, days) } }.awaitAll().toMap() }
    }
    val series = remember(selected, history, days) { comparisonSeries(selected, history.orEmpty(), days) }
    WalletPage(modifier, ui.t("Token Compare", "Сравнение активов"), back) {
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            for (asset in selected) AssistChip({ selected = selected - asset }, { Text(asset.ticker) }, trailingIcon = {
                Icon(Icons.Outlined.Close, ui.t("Remove", "Убрать"), Modifier.size(13.dp))
            })
        }
        if (selected.size < 3) Dropdown(ui.t("Add asset", "Добавить актив"), "+", assets.filter { it !in selected && (!it.tokenized || it.id in ui.quotes) }
            .map { it.id to "${it.ticker} · ${it.name}" }) { selected = selected + assetById.getValue(it) }
        RangeTabs(ui, days) { days = it }
        if (history == null && selected.isNotEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
        else MarketChart(ui, series) { percent(it, ui.prefs.language) }
        for (asset in selected) SurfacePanel {
            val line = series.firstOrNull { it.label == asset.ticker }
            val quote = ui.quotes[asset.id]
            InfoLine(asset.name, percent(line?.points?.lastOrNull()?.value, ui.prefs.language))
            InfoLine(ui.t("Market cap", "Капитализация"), ui.amount(quote?.cap, false))
            InfoLine(ui.t("24h volume", "Объём за 24 ч"), ui.amount(quote?.volume, false))
            InfoLine(ui.t("Volatility", "Волатильность"), percent(line?.volatility, ui.prefs.language))
        }
        if (selected.isNotEmpty() && history != null && series.size != selected.size) TextButton({ retry++ }) { Text(ui.t("Retry", "Повторить")) }
    }
}

@Composable fun MarketChart(ui: WalletUi, lines: List<ChartLine>, format: (BigDecimal?) -> String) {
    val active = lines.filter { it.points.size >= 2 }
    if (active.isEmpty()) {
        Text(ui.t("No chart data", "Недостаточно данных для графика"), style = MaterialTheme.typography.labelMedium)
        return
    }
    val colors = listOf(MaterialTheme.colorScheme.primary, Color(0xFF188C75), Color(0xFFB26A24))
    val first = active.minOf { it.points.first().time }
    val last = active.maxOf { it.points.last().time }
    val extent = (last - first).coerceAtLeast(1)
    val low = active.minOf { line -> line.points.minOf { it.value.toDouble() } }
    val high = active.maxOf { line -> line.points.maxOf { it.value.toDouble() } }
    val range = (high - low).takeIf { it > 0 } ?: 1.0
    var cursor by remember(active) { mutableStateOf<Float?>(null) }
    val selected = cursor?.let { first + (extent * it).toLong() }
    val grid = MaterialTheme.colorScheme.outlineVariant
    val ink = MaterialTheme.colorScheme.onSurface
    SurfacePanel {
        val summary = active.map { line ->
            val point = selected?.let { time -> line.points.minByOrNull { abs(it.time - time) } } ?: line.points.last()
            "${line.label} ${format(point.value)}"
        }
        Text(summary.joinToString("   "), style = MaterialTheme.typography.labelMedium)
        if (selected != null) Text(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, locale(ui.prefs.language)).format(Date(selected)),
            style = MaterialTheme.typography.labelSmall)
        Canvas(Modifier.fillMaxWidth().height(168.dp)
            .pointerInput(first, last) { detectTapGestures { cursor = (it.x / size.width).coerceIn(0f, 1f) } }
            .pointerInput(first, last) { detectHorizontalDragGestures { change, _ -> cursor = (change.position.x / size.width).coerceIn(0f, 1f) } }) {
            fun xy(point: Observation) = Offset((point.time - first).toFloat() / extent * size.width,
                if (high == low) size.height / 2 else (0.08f + 0.84f * ((high - point.value.toDouble()) / range).toFloat()) * size.height)
            for (divider in 1..3) {
                val level = divider * size.height / 4
                drawLine(grid, Offset(0f, level), Offset(size.width, level))
            }
            for ((index, line) in active.withIndex()) {
                val path = Path()
                for ((pointIndex, point) in line.points.withIndex()) {
                    val coord = xy(point)
                    if (pointIndex == 0) path.moveTo(coord.x, coord.y) else path.lineTo(coord.x, coord.y)
                }
                val color = colors[index % colors.size]
                drawPath(path, color, style = Stroke(width = 2.dp.toPx()))
                if (selected != null) line.points.minByOrNull { abs(it.time - selected) }?.let { drawCircle(color, 4.dp.toPx(), xy(it)) }
            }
            cursor?.let { val x = it * size.width; drawLine(ink, Offset(x, 0f), Offset(x, size.height)) }
        }
    }
}

@Composable fun Analytics(modifier: Modifier, ui: WalletUi, initial: Int, back: () -> Unit) {
    var days by remember(initial) { mutableIntStateOf(initial) }
    val stats = remember(ui.portfolio, days) { ui.portfolio.recap(days, System.currentTimeMillis()) }
    WalletPage(modifier, ui.t("Portfolio analytics", "Аналитика портфеля"), back) {
        LedgerAmount(ui.amount(ui.portfolio.value(ui.prices)))
        RangeTabs(ui, days) { days = it }
        if (!ui.prefs.hidden) MarketChart(ui, listOf(ChartLine(ui.t("Portfolio", "Портфель"), stats.points))) { ui.amount(it) }
        SurfacePanel {
            InfoLine(ui.t("Total return", "Доходность"), if (ui.prefs.hidden) "••••" else percent(stats.percent, ui.prefs.language))
            InfoLine(ui.t("Profit & Loss", "Прибыль и убыток"), ui.amount(stats.profit))
            InfoLine(ui.t("Portfolio value change", "Изменение стоимости"), ui.amount(stats.valueChange))
            InfoLine(ui.t("Trades", "Сделки"), stats.trades.toString())
            InfoLine(ui.t("Best asset by realized P&L", "Лучший актив по прибыли"), stats.best?.let(::ticker) ?: "—")
        }
        for ((asset, holding) in ui.portfolio.holdings) {
            val price = ui.prices[asset]
            SurfacePanel { InfoLine(ticker(asset), ui.amount(price?.times(holding.units))); InfoLine(ui.t("Unrealized P&L", "Нереализованная прибыль"), ui.amount(price?.let { it * holding.units - holding.basis })) }
        }
    }
}

@Composable fun InfoLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        Text(value, style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}
