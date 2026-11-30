package app.veltrix.simulation

import java.math.BigDecimal
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private const val backupFormat = "VELTRIX-ANDROID-1"
const val backupMaxBytes = 16 * 1024 * 1024

@Serializable private data class Backup(val format: String, val ledger: Ledger)

fun exportLedger(ledger: Ledger): ByteArray = Json.encodeToString(Backup(backupFormat, ledger)).encodeToByteArray()

fun importLedger(data: ByteArray): Ledger {
    require(data.size <= backupMaxBytes)
    val backup = Json.decodeFromString<Backup>(data.decodeToString())
    require(backup.format == backupFormat)
    val ledger = backup.ledger
    val ids = ledger.portfolios.map(Portfolio::id).toSet()
    require(ids.size == ledger.portfolios.size && ledger.selected in ids)
    require(ledger.requests.map(PaymentRequest::id).toSet().size == ledger.requests.size)
    require(ledger.requests.all { it.owner in ids && it.asset in assetById && it.units.signum() > 0 })
    for (p in ledger.portfolios) {
        require(p.name.isNotBlank() && p.cash.signum() >= 0 && p.freeCash().signum() >= 0)
        require(p.holdings.all { (key, position) -> key in assetById && position.units.signum() > 0 && position.basis.signum() >= 0 })
        require((p.holdings.keys + p.orders.map(Order::asset) + p.stakes.map(Stake::asset)).all { p.freeUnits(it).signum() >= 0 })
        require(p.history.size <= 12_000 && p.history.zipWithNext().all { (a, b) -> a.time < b.time })
        require(p.orders.map(Order::id).toSet().size == p.orders.size)
        require(p.orders.all { order ->
            val reserve = if (order.buy) (order.units * order.price).settlement() * (BigDecimal.ONE + order.feeRate) else order.units
            order.asset in assetById && order.units.signum() > 0 && order.price.signum() > 0 && order.reserved.signum() > 0 &&
                order.feeRate.signum() >= 0 && order.feeRate < BigDecimal.ONE && order.status in setOf("open", "filled", "cancelled") &&
                order.reserved.compareTo(reserve) == 0
        })
        require(p.stakes.map(Stake::id).toSet().size == p.stakes.size)
        require(p.stakes.all { it.asset in stakeRates && it.units.signum() > 0 && it.rate.signum() >= 0 && it.rate <= BigDecimal.ONE &&
            it.term in setOf(0, 7, 30, 90) && it.credited >= it.opened && (it.term == 0 || it.credited <= it.maturity) })
        require(p.cards.map(Card::id).toSet().size == p.cards.size)
        require(p.cards.all { it.name.isNotBlank() && it.balance.signum() >= 0 && it.design in 0..21 && (it.limit?.signum() ?: 0) >= 0 })
        require(p.primaryCard == null || p.cards.any { it.id == p.primaryCard })
        require(p.entries.map(Entry::id).toSet().size == p.entries.size && p.entries.all { it.units.signum() >= 0 })
    }
    return ledger
}
