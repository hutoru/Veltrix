package app.veltrix.simulation

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

fun locale(language: String): Locale = if (language == "system") Locale.getDefault() else Locale.forLanguageTag(language)
fun money(value: BigDecimal?, unit: String = "USD", language: String = "system", rate: BigDecimal? = BigDecimal.ONE): String {
    if (value == null || rate == null) return "—"
    return NumberFormat.getCurrencyInstance(locale(language)).apply {
        currency = Currency.getInstance(unit)
        minimumFractionDigits = 2
        maximumFractionDigits = if ((value * rate).abs() < BigDecimal.ONE) 8 else 2
    }.format(value * rate)
}

fun percent(value: BigDecimal?, language: String = "system"): String {
    if (value == null) return "—"
    val rounded = value.setScale(2, RoundingMode.HALF_EVEN)
    return NumberFormat.getPercentInstance(locale(language)).apply {
        minimumFractionDigits = 2
        maximumFractionDigits = 2
    }.format(rounded.movePointLeft(2))
}

class WalletModel(application: Application) : AndroidViewModel(application) {
    private val app = application as VeltrixApplication
    private val store = app.storage
    private val state = MutableStateFlow<Ledger?>(null)
    private val commits = Mutex()
    val ledger = state.asStateFlow()
    val preferences = store.preferences.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val quotes = MutableStateFlow<Map<String, Quote>>(emptyMap())
    val rates = MutableStateFlow<Map<String, BigDecimal>>(emptyMap())
    val refreshing = MutableStateFlow(false)
    val busy = MutableStateFlow(false)
    val marketUnavailable = MutableStateFlow(false)
    val message = MutableStateFlow<String?>(null)

    init {
        viewModelScope.launch {
            try {
                store.initialize()
                state.value = requireNotNull(store.ledger.first())
                quotes.value = app.market.savedQuotes().associateBy(Quote::asset)
                rates.value = app.market.savedRates()
                refresh()
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                message.value = "storage"
            }
        }
    }

    fun readyQuotes(now: Long = System.currentTimeMillis()): Map<String, BigDecimal> = quotes.value.values
        .filter { now - it.at in 0..300_000 }.associate { it.asset to it.price }

    fun refresh() {
        if (refreshing.value) return
        refreshing.value = true
        viewModelScope.launch {
            try {
                val pendingRates = async { safe { app.market.rates() } }
                val fetched = safe { app.market.quotes() }
                marketUnavailable.value = fetched == null
                if (fetched != null) {
                    quotes.value = quotes.value + fetched.associateBy(Quote::asset)
                    val now = System.currentTimeMillis()
                    val prices = readyQuotes(now)
                    val changes = persist { old ->
                        old.copy(portfolios = old.portfolios.map { previous ->
                            val filled = Settlement.fill(previous, prices, now)
                            filled.observe(prices, now, force = filled != previous)
                        })
                    }
                    notifyChanges(changes)
                }
                pendingRates.await()?.let { rates.value = it }
                updateWidgets(app)
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                message.value = "storage"
            } finally { refreshing.value = false }
        }
    }

    suspend fun history(asset: Asset, days: Int): List<Observation> = safe { app.market.history(asset, days) }.orEmpty()

    fun change(onSuccess: (() -> Unit)? = null, notify: Boolean = true,
               action: (Ledger, Map<String, BigDecimal>, Long) -> Ledger) {
        val selected = ledger.value?.selected ?: return
        if (busy.value) return
        busy.value = true
        viewModelScope.launch {
            try {
                val now = System.currentTimeMillis()
                val prices = readyQuotes(now)
                val changes = persist { previous ->
                    require(previous.selected == selected)
                    val modified = action(previous, prices, now)
                    modified.copy(portfolios = modified.portfolios.map { portfolio ->
                        if (portfolio == previous.portfolios.firstOrNull { it.id == portfolio.id }) portfolio
                        else portfolio.observe(prices, now, force = true)
                    })
                }
                onSuccess?.invoke()
                if (notify) notifyChanges(changes)
                updateWidgets(app)
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                message.value = "operation"
            } finally { busy.value = false }
        }
    }

    fun select(portfolio: String) {
        if (ledger.value?.selected == portfolio) return
        change(notify = false) { state, _, _ ->
            require(state.portfolios.any { it.id == portfolio })
            state.copy(selected = portfolio)
        }
    }

    fun set(key: String, value: Boolean) = preference { store.set(key, value) }
    fun set(key: String, value: String) = preference { store.set(key, value) }
    fun favorite(asset: String) = preference { store.toggleFavorite(asset) }

    private suspend fun persist(transform: (Ledger) -> Ledger): Pair<Ledger, Ledger> = commits.withLock {
        store.save(transform).also { state.value = it.second }
    }

    private fun preference(change: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                change()
                updateWidgets(app)
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                message.value = "storage"
            }
        }
    }

    private suspend fun notifyChanges(changes: Pair<Ledger, Ledger>) {
        if (changes.first == changes.second) return
        val prefs = store.preferences.first()
        for (portfolio in changes.second.portfolios) {
            val previous = changes.first.portfolios.firstOrNull { it.id == portfolio.id }
            for (entry in portfolio.entries.drop(previous?.entries?.size ?: 0)) {
                if (entry.type != "adjustment" && prefs.notifications) postOperation(app, prefs, portfolio, entry, rates.value)
            }
            val priorOrders = previous?.orders?.associateBy(Order::id).orEmpty()
            for (order in portfolio.orders) {
                if (order.status == priorOrders[order.id]?.status) continue
                if (order.status == "open" && prefs.notifications) postPendingOrder(app, prefs, portfolio, order, rates.value)
                if (order.status == "cancelled") cancelOperation(app, order.id)
            }
            val oldStakes = previous?.stakes.orEmpty().associateBy(Stake::id)
            val newStakes = portfolio.stakes.associateBy(Stake::id)
            for ((id, _) in oldStakes) if (id !in newStakes) cancelStakeMaturity(app, id)
            if (prefs.notifications) for ((id, stake) in newStakes) if (id !in oldStakes) scheduleStakeMaturity(app, stake)
        }
    }

    private suspend fun <T> safe(operation: suspend () -> T): T? = try { operation() } catch (failure: Exception) {
        if (failure is CancellationException) throw failure
        null
    }
}
