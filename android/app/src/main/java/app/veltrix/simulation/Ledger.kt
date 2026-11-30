package app.veltrix.simulation

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.util.UUID
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

typealias Money = @Serializable(with = DecimalString::class) BigDecimal

object DecimalString : KSerializer<BigDecimal> {
    override val descriptor = PrimitiveSerialDescriptor("Decimal", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: BigDecimal) = encoder.encodeString(value.toPlainString())
    override fun deserialize(decoder: Decoder): BigDecimal = decoder.decodeString().toBigDecimal().also {
        require(it.precision() <= 128 && it.scale() in -128..128)
    }
}

private val zero = BigDecimal.ZERO
private val context = MathContext.DECIMAL128
val defaultFee = "0.001".toBigDecimal()
private val daysInYear = 31_536_000.toBigDecimal()
const val dayMillis = 86_400_000L
fun id(): String = UUID.randomUUID().toString()
fun BigDecimal.view(): String = stripTrailingZeros().toPlainString()
fun BigDecimal.positive(): BigDecimal = apply { require(signum() > 0 && precision() <= 38) }
fun BigDecimal.ratio(divisor: BigDecimal): BigDecimal = divide(divisor, context)
fun BigDecimal.settlement(): BigDecimal = setScale(16, RoundingMode.DOWN).takeIf { it.signum() != 0 } ?: this
fun String.amount(): BigDecimal? = trim().replace(',', '.').takeIf { it.matches(Regex("[0-9]*\\.?[0-9]+")) }
    ?.toBigDecimalOrNull()?.takeIf { it.precision() <= 38 && it.scale() <= 30 && it.signum() > 0 }

@Serializable data class Holding(val units: Money, val basis: Money)
@Serializable data class Observation(val time: Long, val value: Money)
@Serializable data class Entry(
    val id: String, val time: Long, val type: String, val asset: String, val units: Money,
    val value: Money? = null, val fee: Money = zero, val profit: Money? = null, val flow: Money = zero,
    val note: String = "", val unknownFlow: Boolean = false, val cardId: String? = null, val reference: String? = null,
    val recurring: Boolean = false, val cashAfter: Money? = null
)

@Serializable data class Order(
    val id: String, val time: Long, val buy: Boolean, val asset: String, val units: Money,
    val price: Money, val feeRate: Money, val reserved: Money, val status: String = "open"
)

@Serializable data class Stake(
    val id: String, val asset: String, val units: Money, val rate: Money, val term: Int,
    val opened: Long, val credited: Long
) {
    val maturity get() = opened + term * dayMillis
    fun creditEnd(now: Long): Long = credited + ((minOf(now, if (term == 0) now else maturity) - credited).coerceAtLeast(0) / 1000) * 1000
    fun reward(now: Long): BigDecimal = (units * rate * ((creditEnd(now) - credited) / 1000).toBigDecimal())
        .ratio(daysInYear).setScale(12, RoundingMode.DOWN)
}

val stakeRates = mapOf("ethereum" to "0.03", "solana" to "0.055", "the-open-network" to "0.04",
    "cardano" to "0.028", "polkadot" to "0.08", "cosmos" to "0.09").mapValues { it.value.toBigDecimal() }

@Serializable data class Card(
    val id: String, val name: String, val design: Int, val balance: Money = zero,
    val frozen: Boolean = false, val limit: Money? = null, val tint: Long? = null
)

@Serializable data class PaymentRequest(val id: String, val owner: String, val asset: String, val units: Money, val paid: Boolean = false)

@Serializable data class Portfolio(
    val id: String, val name: String, val cash: Money = zero, val holdings: Map<String, Holding> = emptyMap(),
    val orders: List<Order> = emptyList(), val entries: List<Entry> = emptyList(), val history: List<Observation> = emptyList(),
    val stakes: List<Stake> = emptyList(), val cards: List<Card> = emptyList(), val primaryCard: String? = null
) {
    fun freeCash() = orders.filter { it.status == "open" && it.buy }.fold(cash) { amount, order -> amount - order.reserved }
    fun freeUnits(asset: String): BigDecimal {
        val units = holdings[asset]?.units ?: zero
        val ordered = orders.filter { it.status == "open" && !it.buy && it.asset == asset }.sumOf { it.units }
        return units - ordered - stakes.filter { it.asset == asset }.sumOf { it.units }
    }

    fun value(prices: Map<String, BigDecimal>): BigDecimal? {
        if (holdings.keys.any { prices[it]?.signum() != 1 }) return null
        return cash + holdings.entries.sumOf { (asset, holding) -> holding.units * prices.getValue(asset) }
    }

    fun observe(prices: Map<String, BigDecimal>, now: Long, force: Boolean): Portfolio {
        val value = value(prices) ?: return this
        val last = history.lastOrNull()
        if (last != null && (now < last.time || !force && now - last.time < 300_000)) return this
        val series = if (last?.time == now) history.dropLast(1) else history
        return copy(history = series.takeLast(11_999) + Observation(now, value))
    }

    fun recap(days: Int, now: Long): Recap {
        val cutoff = now - days * dayMillis
        val unknown = entries.lastOrNull { it.time <= now && it.unknownFlow }?.time ?: Long.MIN_VALUE
        val points = history.filter { it.time >= cutoff && it.time > unknown && it.time <= now }
        val trades = entries.filter { it.time in cutoff..now && it.type in setOf("buy", "sell", "swap") }
        val best = trades.filter { it.profit != null }.groupBy(Entry::asset).maxByOrNull { it.value.sumOf { trade -> trade.profit ?: zero } }?.key
        if (points.size < 2) return Recap(null, null, null, trades.size, best, emptyList())
        val first = points.first()
        val last = points.last()
        val flows = entries.filter { it.time > first.time && it.time <= last.time && it.flow.signum() != 0 }.sortedBy(Entry::time)
        var net = zero
        var index = 0
        val adjusted = points.map { point ->
            while (index < flows.size && flows[index].time <= point.time) net += flows[index++].flow
            point.copy(value = point.value - first.value - net)
        }
        val basis = flows.fold(first.value) { total, entry ->
            total + entry.flow * (last.time - entry.time).toBigDecimal().ratio((last.time - first.time).toBigDecimal())
        }
        val profit = adjusted.last().value
        return Recap(profit, if (basis.signum() > 0) profit.ratio(basis) * 100.toBigDecimal() else null,
            last.value - first.value, trades.size, best, adjusted)
    }
}

data class Recap(val profit: BigDecimal?, val percent: BigDecimal?, val valueChange: BigDecimal?, val trades: Int,
                 val best: String?, val points: List<Observation>)

@Serializable data class Ledger(val portfolios: List<Portfolio>, val selected: String, val requests: List<PaymentRequest> = emptyList()) {
    val active: Portfolio get() = portfolios.first { it.id == selected }
    fun update(portfolio: Portfolio): Ledger = copy(portfolios = portfolios.map { if (it.id == portfolio.id) portfolio else it })

    companion object {
        fun fresh(): Ledger {
            val portfolio = Portfolio(id(), "Main", 10_000.toBigDecimal()).observe(emptyMap(), System.currentTimeMillis(), true)
            return Ledger(listOf(portfolio), portfolio.id)
        }
    }
}

object Settlement {
    fun trade(p: Portfolio, buy: Boolean, asset: String, units: BigDecimal, price: BigDecimal,
              time: Long, tradeId: String = id(), rate: BigDecimal = defaultFee): Portfolio {
        val gross = (units.positive() * price.positive()).settlement().positive()
        val fee = gross * rate
        val payment = if (buy) gross + fee else gross - fee
        val result = if (buy) {
            require(p.freeCash() >= payment)
            add(p.copy(cash = p.cash - payment), asset, units, payment) to null
        } else {
            val (reduced, basis) = remove(p, asset, units)
            reduced.copy(cash = reduced.cash + payment) to (payment - basis)
        }
        return result.first.record(Entry(tradeId, time, if (buy) "buy" else "sell", asset, units, payment, fee, result.second))
    }

    fun order(p: Portfolio, buy: Boolean, asset: String, units: BigDecimal, limit: BigDecimal, now: Long): Portfolio {
        val gross = (units.positive() * limit.positive()).settlement().positive()
        val reserve = if (buy) gross * (BigDecimal.ONE + defaultFee) else units
        require(if (buy) p.freeCash() >= reserve else p.freeUnits(asset) >= reserve)
        return p.copy(orders = p.orders + Order(id(), now, buy, asset, units, limit, defaultFee, reserve))
    }

    fun fill(p: Portfolio, quotes: Map<String, BigDecimal>, now: Long): Portfolio = p.orders.fold(p) { ledger, order ->
        val quote = quotes[order.asset]
        if (quote == null || order.status != "open" || if (order.buy) quote > order.price else quote < order.price) ledger
        else {
            val ready = ledger.copy(orders = ledger.orders.map { if (it.id == order.id) it.copy(status = "filled") else it })
            runCatching { trade(ready, order.buy, order.asset, order.units, quote, now, order.id, order.feeRate) }.getOrDefault(ledger)
        }
    }

    fun swap(p: Portfolio, source: String, target: String, units: BigDecimal, quotes: Map<String, BigDecimal>, now: Long): Portfolio {
        require(source != target)
        val (reduced, basis) = remove(p, source, units)
        val gross = units * quotes.getValue(source)
        val fee = gross * defaultFee
        val net = gross - fee
        val received = net.ratio(quotes.getValue(target)).setScale(18, RoundingMode.DOWN).positive()
        return add(reduced, target, received, net).record(Entry(id(), now, "swap", source, units, net, fee, net - basis, note = target))
    }

    fun transfer(p: Portfolio, incoming: Boolean, asset: String, units: BigDecimal, quote: BigDecimal, now: Long,
                 label: String, reference: String = id()): Portfolio {
        val value = units.positive() * quote.positive()
        val result = if (incoming) add(p, asset, units, value) else remove(p, asset, units).first
        return result.record(Entry(reference, now, if (incoming) "receive" else "send", asset, units, value,
            flow = if (incoming) value else -value, note = label))
    }

    fun pay(ledger: Ledger, requestId: String, prices: Map<String, BigDecimal>, now: Long): Ledger {
        val request = ledger.requests.first { it.id == requestId }
        require(!request.paid && ledger.selected != request.owner)
        val payer = ledger.active
        val receiver = ledger.portfolios.first { it.id == request.owner }
        val quote = prices.getValue(request.asset)
        return ledger.update(transfer(payer, false, request.asset, request.units, quote, now, receiver.name, requestId))
            .update(transfer(receiver, true, request.asset, request.units, quote, now, payer.name, requestId))
            .copy(requests = ledger.requests.map { if (it.id == requestId) it.copy(paid = true) else it })
    }

    fun stake(p: Portfolio, asset: String, units: BigDecimal, term: Int, now: Long): Portfolio {
        require(units >= "0.01".toBigDecimal() && units <= p.freeUnits(asset) && term in listOf(0, 7, 30, 90))
        return p.copy(stakes = p.stakes + Stake(id(), asset, units, stakeRates.getValue(asset), term, now, now))
    }

    fun claim(p: Portfolio, stakeId: String, close: Boolean, now: Long, quote: BigDecimal?): Portfolio {
        val stake = p.stakes.first { it.id == stakeId }
        require(stake.term == 0 || now >= stake.maturity)
        val reward = stake.reward(now)
        require(close || reward.signum() > 0)
        val updated = p.copy(stakes = if (close) p.stakes.filterNot { it.id == stakeId }
            else p.stakes.map { if (it.id == stakeId) it.copy(credited = stake.creditEnd(now)) else it })
        return if (reward.signum() == 0) updated else add(updated, stake.asset, reward, zero)
            .record(Entry(id(), now, "stakeReward", stake.asset, reward, quote?.times(reward), note = stakeId))
    }

    fun adjustCash(p: Portfolio, balance: BigDecimal, now: Long, adjustment: Boolean): Portfolio {
        require(balance.signum() >= 0)
        val delta = if (adjustment) balance - p.cash else balance.positive()
        val updated = p.copy(cash = p.cash + delta)
        require(updated.freeCash().signum() >= 0)
        return updated.record(Entry(id(), now, if (adjustment) "adjustment" else "deposit", "USD", delta.abs(), delta.abs(), flow = delta))
    }

    fun adjustAsset(p: Portfolio, asset: String, units: BigDecimal, average: BigDecimal, quote: BigDecimal?, now: Long): Portfolio {
        require(units.signum() >= 0 && average.signum() >= 0)
        val adjusted = p.copy(holdings = if (units.signum() == 0) p.holdings - asset else p.holdings + (asset to Holding(units, units * average)))
        require(adjusted.freeUnits(asset).signum() >= 0)
        val change = units - (p.holdings[asset]?.units ?: zero)
        val flow = quote?.times(change)
        return adjusted.record(Entry(id(), now, "adjustment", asset, change.abs(), flow?.abs(), flow = flow ?: zero,
            unknownFlow = change.signum() != 0 && quote == null))
    }

    fun cardMoney(p: Portfolio, cardId: String, units: BigDecimal, add: Boolean, now: Long): Portfolio {
        val card = p.cards.first { it.id == cardId }
        val amount = units.positive()
        require(if (add) !card.frozen && p.freeCash() >= amount else card.balance >= amount)
        val moved = if (add) amount else -amount
        return p.copy(cash = p.cash - moved, cards = p.cards.map { if (it.id == cardId) card.copy(balance = card.balance + moved) else it })
            .record(Entry(id(), now, if (add) "cardTopUp" else "cardReturn", "USD", amount, amount, flow = -moved, cardId = cardId))
    }

    fun cardPayment(p: Portfolio, cardId: String, units: BigDecimal, merchant: String, now: Long, recurring: Boolean): Portfolio {
        val card = p.cards.first { it.id == cardId }
        val amount = units.positive()
        require(!card.frozen && card.balance >= amount && (card.limit == null || card.limit >= amount) && merchant.isNotBlank())
        return p.copy(cards = p.cards.map { if (it.id == cardId) card.copy(balance = card.balance - amount) else it })
            .record(Entry(id(), now, "cardPayment", "USD", amount, amount, note = merchant, cardId = cardId, recurring = recurring))
    }

    fun cardRefund(p: Portfolio, cardId: String, paymentId: String, now: Long): Portfolio {
        val card = p.cards.first { it.id == cardId }
        val payment = p.entries.first { it.id == paymentId && it.cardId == cardId && it.type == "cardPayment" }
        require(p.entries.none { it.type == "refund" && it.reference == paymentId })
        return p.copy(cards = p.cards.map { if (it.id == cardId) card.copy(balance = card.balance + payment.units) else it })
            .record(Entry(id(), now, "refund", "USD", payment.units, payment.units, note = payment.note,
                cardId = cardId, reference = paymentId, recurring = payment.recurring))
    }

    private fun add(p: Portfolio, asset: String, units: BigDecimal, basis: BigDecimal): Portfolio {
        val old = p.holdings[asset] ?: Holding(zero, zero)
        return p.copy(holdings = p.holdings + (asset to Holding(old.units + units, old.basis + basis)))
    }

    private fun remove(p: Portfolio, asset: String, units: BigDecimal): Pair<Portfolio, BigDecimal> {
        require(p.freeUnits(asset) >= units.positive())
        val holding = p.holdings.getValue(asset)
        if (units.compareTo(holding.units) == 0) return p.copy(holdings = p.holdings - asset) to holding.basis
        val basis = minOf(holding.basis, (holding.basis * units.ratio(holding.units)).setScale(12, RoundingMode.HALF_EVEN))
        return p.copy(holdings = p.holdings + (asset to Holding(holding.units - units, holding.basis - basis))) to basis
    }
}

fun Portfolio.record(entry: Entry) = copy(entries = entries + entry.copy(cashAfter = freeCash()))
