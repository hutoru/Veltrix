package app.veltrix.simulation

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.AlarmManager
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import java.math.BigDecimal
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch

fun translate(language: String, english: String, russian: String): String = if (locale(language).language == "ru") russian else english
fun operation(language: String, type: String): String = when (type) {
    "buy" -> translate(language, "Buy", "Покупка")
    "sell" -> translate(language, "Sell", "Продажа")
    "swap" -> translate(language, "Swap", "Обмен")
    "send" -> translate(language, "Send", "Отправка")
    "receive" -> translate(language, "Receive", "Получение")
    "deposit" -> translate(language, "Deposit", "Пополнение")
    "adjustment" -> translate(language, "Adjustment", "Корректировка")
    "stakeReward" -> translate(language, "Staking reward", "Награда стейкинга")
    "cardTopUp" -> translate(language, "Card top-up", "Пополнение карты")
    "cardReturn" -> translate(language, "Card return", "Возврат с карты")
    "cardPayment" -> translate(language, "Card payment", "Оплата картой")
    "refund" -> translate(language, "Refund", "Возврат платежа")
    else -> "VELTRIX"
}

private fun appLink(context: Context, route: String, record: String? = null): PendingIntent {
    val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra("route", route).putExtra("record", record)
    return PendingIntent.getActivity(context, (record ?: route).hashCode(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
}

private fun operationChannel(context: Context, language: String): NotificationManager {
    val manager = context.getSystemService(NotificationManager::class.java)
    manager.createNotificationChannel(NotificationChannel("operations", translate(language, "Operations", "Операции"),
        NotificationManager.IMPORTANCE_DEFAULT))
    return manager
}

private fun canNotify(context: Context): Boolean = NotificationManagerCompat.from(context).areNotificationsEnabled() &&
    (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

private fun walletCurrency(amount: BigDecimal?, prefs: Preferences, rates: Map<String, BigDecimal>): String {
    val rate = rates[prefs.currency]
    return if (rate != null) money(amount, prefs.currency, prefs.language, rate) else money(amount, language = prefs.language)
}

fun postOperation(context: Context, prefs: Preferences, portfolio: Portfolio, entry: Entry, rates: Map<String, BigDecimal>) {
    if (!canNotify(context)) return
    val private = prefs.hideNotifications || prefs.hidden
    val language = prefs.language
    val amount = entry.value?.let { walletCurrency(it, prefs, rates) } ?: "${entry.units.view()} ${ticker(entry.asset)}"
    val text = if (private) translate(language, "Operation saved", "Операция сохранена") else
        "$amount · ${translate(language, "Available", "Доступно")} ${walletCurrency(entry.cashAfter ?: portfolio.freeCash(), prefs, rates)}"
    val notification = NotificationCompat.Builder(context, "operations").setSmallIcon(R.drawable.notification_mark)
        .setContentTitle(operation(language, entry.type)).setContentText(text).setAutoCancel(true)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setContentIntent(appLink(context, "activity", entry.id)).build()
    operationChannel(context, language).notify(entry.id.hashCode(), notification)
}

fun postPendingOrder(context: Context, prefs: Preferences, portfolio: Portfolio, order: Order, rates: Map<String, BigDecimal>) {
    if (!canNotify(context)) return
    val language = prefs.language
    val title = translate(language, "Open limit order", "Открытый лимитный ордер")
    val text = if (prefs.hideNotifications || prefs.hidden) title else
        "${order.units.view()} ${ticker(order.asset)} · ${walletCurrency(order.price, prefs, rates)} · ${translate(language, "Available", "Доступно")} ${walletCurrency(portfolio.freeCash(), prefs, rates)}"
    val notification = NotificationCompat.Builder(context, "operations").setSmallIcon(R.drawable.notification_mark)
        .setContentTitle(title).setContentText(text).setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setOngoing(true).setContentIntent(appLink(context, "activity", order.id)).build()
    operationChannel(context, language).notify(order.id.hashCode(), notification)
}

fun cancelOperation(context: Context, id: String) = context.getSystemService(NotificationManager::class.java).cancel(id.hashCode())

private fun maturityAlarm(context: Context, id: String, flags: Int): PendingIntent? = PendingIntent.getBroadcast(context, id.hashCode(),
    Intent(context, EarnMaturityReceiver::class.java).putExtra("stake", id), flags or PendingIntent.FLAG_IMMUTABLE)

fun scheduleStakeMaturity(context: Context, stake: Stake) {
    if (stake.term == 0 || stake.maturity <= System.currentTimeMillis()) return
    val alarm = maturityAlarm(context, stake.id, PendingIntent.FLAG_UPDATE_CURRENT) ?: return
    context.getSystemService(AlarmManager::class.java).set(AlarmManager.RTC_WAKEUP, stake.maturity, alarm)
}

fun cancelStakeMaturity(context: Context, id: String) {
    val alarm = maturityAlarm(context, id, PendingIntent.FLAG_NO_CREATE) ?: return
    context.getSystemService(AlarmManager::class.java).cancel(alarm)
}

class EarnMaturityReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra("stake") ?: return
        val app = context.applicationContext as VeltrixApplication
        val pending = goAsync()
        app.background.launch {
            try {
                val (state, prefs) = app.storage.current()
                val stake = state?.portfolios?.asSequence()?.flatMap { it.stakes.asSequence() }?.firstOrNull { it.id == id }
                    ?: return@launch
                if (!prefs.notifications || !canNotify(app) || stake.maturity > System.currentTimeMillis()) return@launch
                val title = translate(prefs.language, "Staking term ended", "Срок стейкинга завершён")
                val body = if (prefs.hideNotifications || prefs.hidden) ticker(stake.asset) else "${stake.units.view()} ${ticker(stake.asset)}"
                val notification = NotificationCompat.Builder(app, "operations").setSmallIcon(R.drawable.notification_mark)
                    .setContentTitle(title).setContentText(body).setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                    .setAutoCancel(true).setContentIntent(appLink(app, "earn")).build()
                operationChannel(app, prefs.language).notify(id.hashCode(), notification)
            } finally { pending.finish() }
        }
    }
}

enum class WidgetKind(val route: String) { BALANCE("home"), MARKET("markets"), EARN("earn"), WEEK("wrappedWeek"), MONTH("wrappedMonth") }

abstract class WalletWidget(private val kind: WidgetKind) : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = update(context, manager, ids)
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) =
        update(context, manager, intArrayOf(id))

    private fun update(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        val app = context.applicationContext as VeltrixApplication
        app.background.launch {
            try { renderWidgets(app, manager, kind, ids) } finally { pending?.finish() }
        }
    }
}

class BalanceWidget : WalletWidget(WidgetKind.BALANCE)
class MarketWidget : WalletWidget(WidgetKind.MARKET)
class EarnWidget : WalletWidget(WidgetKind.EARN)
class WeeklyWidget : WalletWidget(WidgetKind.WEEK)
class MonthlyWidget : WalletWidget(WidgetKind.MONTH)

fun updateWidgets(app: VeltrixApplication) {
    app.background.launch {
        val manager = AppWidgetManager.getInstance(app)
        val providers = listOf(WidgetKind.BALANCE to BalanceWidget::class.java, WidgetKind.MARKET to MarketWidget::class.java,
            WidgetKind.EARN to EarnWidget::class.java, WidgetKind.WEEK to WeeklyWidget::class.java, WidgetKind.MONTH to MonthlyWidget::class.java)
        for ((kind, provider) in providers) {
            val ids = manager.getAppWidgetIds(ComponentName(app, provider))
            if (ids.isNotEmpty()) renderWidgets(app, manager, kind, ids)
        }
    }
}

private suspend fun renderWidgets(app: VeltrixApplication, manager: AppWidgetManager, kind: WidgetKind, ids: IntArray) {
    val (state, prefs) = app.storage.current()
    val portfolio = state?.active
    val quotes = app.market.savedQuotes().associateBy(Quote::asset)
    val rates = app.market.savedRates()
    val prices = quotes.mapValues { it.value.price }
    val hidden = prefs.hideWidget || prefs.hidden
    val language = prefs.language
    val light = prefs.theme == "light" || prefs.theme == "system" &&
        app.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK != Configuration.UI_MODE_NIGHT_YES
    val wrapped = kind == WidgetKind.WEEK || kind == WidgetKind.MONTH
    val backdrop = when {
        wrapped -> R.drawable.widget_wrapped
        light -> R.drawable.widget_light
        prefs.theme == "dark" || prefs.theme == "system" -> R.drawable.widget_black
        else -> R.drawable.widget_midnight
    }
    val color = if (light && !wrapped) Color.rgb(17, 19, 26) else Color.WHITE
    val timestamp = if (kind == WidgetKind.MARKET) quotes.values.maxOfOrNull(Quote::at) else portfolio?.history?.lastOrNull()?.time
    val recap = portfolio?.recap(if (kind == WidgetKind.MONTH) 30 else 7, System.currentTimeMillis())
    for (id in ids) {
        val options = manager.getAppWidgetOptions(id)
        val showGraph = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT) >= 118 ||
            options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH) >= 180
        val large = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT) >= 190
        val views = RemoteViews(app.packageName, R.layout.portfolio_widget)
        views.setInt(R.id.widget_root, "setBackgroundResource", backdrop)
        for (text in listOf(R.id.widget_title, R.id.widget_value, R.id.widget_details, R.id.widget_updated)) views.setTextColor(text, color)
        val title: String
        var headline = ""
        var detail = ""
        fun displayed(value: String): String = if (hidden) "••••" else value
        when (kind) {
            WidgetKind.BALANCE -> {
                title = translate(language, "Portfolio Balance", "Баланс портфеля")
                headline = displayed(walletCurrency(portfolio?.value(prices), prefs, rates))
                detail = "${translate(language, "7D", "7 д")} · ${displayed(percent(recap?.percent, language))}"
                if (large) detail += portfolio?.holdings?.entries.orEmpty().sortedByDescending { (asset, holding) ->
                    (prices[asset] ?: java.math.BigDecimal.ZERO) * holding.units
                }.take(4).joinToString(separator = "\n", prefix = "\n") { (asset, held) ->
                    "${ticker(asset)}  ${displayed(walletCurrency(prices[asset]?.times(held.units), prefs, rates))}"
                }
            }
            WidgetKind.MARKET -> {
                title = translate(language, "Market Watch", "Избранное на рынке")
                detail = prefs.favorites.take(if (large) 6 else 3).joinToString("\n") { asset ->
                    "${ticker(asset)}  ${displayed(walletCurrency(quotes[asset]?.price, prefs, rates))}"
                }
            }
            WidgetKind.EARN -> {
                title = translate(language, "Earn", "Стейкинг")
                headline = "${portfolio?.stakes?.size ?: 0}"
                detail = portfolio?.stakes.orEmpty().groupBy(Stake::asset).entries.take(if (large) 5 else 3)
                    .joinToString("\n") { (asset, stakes) -> "${ticker(asset)}  ${displayed(stakes.sumOf(Stake::units).view())}" }
            }
            WidgetKind.WEEK, WidgetKind.MONTH -> {
                title = if (kind == WidgetKind.WEEK) translate(language, "Wrapped · Week", "Wrapped · Неделя")
                    else translate(language, "Wrapped · Month", "Wrapped · Месяц")
                headline = displayed(percent(recap?.percent, language))
                if (recap != null) detail = "P&L ${displayed(walletCurrency(recap.profit, prefs, rates))}   Δ ${displayed(walletCurrency(recap.valueChange, prefs, rates))}\n" +
                    "${translate(language, "Trades", "Сделки")} ${recap.trades}   ${translate(language, "Best", "Лучший")} ${recap.best?.let(::ticker) ?: "—"}"
            }
        }
        if (portfolio == null) detail = translate(language, "Open VELTRIX to sync", "Откройте VELTRIX для обновления")
        views.setTextViewText(R.id.widget_title, title)
        views.setTextViewText(R.id.widget_value, headline)
        views.setViewVisibility(R.id.widget_value, if (headline.isBlank()) View.GONE else View.VISIBLE)
        views.setTextViewText(R.id.widget_details, detail.ifBlank { translate(language, "No positions yet", "Пока пусто") })
        views.setTextViewText(R.id.widget_updated, timestamp?.takeIf { it > 0 }?.let {
            DateFormat.getTimeInstance(DateFormat.SHORT, locale(language)).format(Date(it))
        }.orEmpty())
        val graph = if (!hidden && showGraph && (kind == WidgetKind.BALANCE || wrapped)) graph(recap?.points.orEmpty(), wrapped) else null
        views.setViewVisibility(R.id.widget_graph, if (graph != null) View.VISIBLE else View.GONE)
        if (graph != null) views.setImageViewBitmap(R.id.widget_graph, graph)
        views.setOnClickPendingIntent(R.id.widget_root, appLink(app, kind.route))
        manager.updateAppWidget(id, views)
    }
}

private fun graph(points: List<Observation>, wrapped: Boolean): Bitmap? {
    if (points.size < 2) return null
    val width = 300
    val height = 70
    val first = points.first().time
    val last = points.last().time
    val highest = points.maxOf { it.value.toDouble() }
    val lowest = points.minOf { it.value.toDouble() }
    val span = (highest - lowest).takeIf { it > 0 } ?: 1.0
    val path = Path()
    for ((index, point) in points.withIndex()) {
        val x = 3 + (width - 6) * (point.time - first).toFloat() / (last - first).coerceAtLeast(1)
        val y = 3 + (height - 6) * ((highest - point.value.toDouble()) / span).toFloat()
        if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { image ->
        Canvas(image).drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (wrapped) Color.rgb(170, 247, 116) else Color.rgb(68, 133, 247)
            style = Paint.Style.STROKE
            strokeWidth = 2.4f
            strokeCap = Paint.Cap.ROUND
        })
    }
}
