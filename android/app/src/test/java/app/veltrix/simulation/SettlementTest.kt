package app.veltrix.simulation

import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal

class SettlementTest {
    private val origin = 1_800_000_000_000L
    private val coin = "ethereum"
    private val quote = 100.toBigDecimal()
    private val initial = Portfolio("a", "A", 1000.toBigDecimal()).observe(emptyMap(), origin, true)

    @Test fun reservedCashIsReleasedExactlyOnceAndFeesAreSettled() {
        val open = Settlement.order(initial, true, coin, 2.toBigDecimal(), quote, origin + 1)
        assertEquals("799.8", open.freeCash().view())
        val filled = Settlement.fill(open, mapOf(coin to quote), origin + 2)
        assertEquals("799.8", filled.cash.view())
        assertEquals(1, filled.entries.size)
        assertEquals("0.2", filled.entries.single().fee.view())
        assertEquals(filled, Settlement.fill(filled, mapOf(coin to quote), origin + 3))
    }

    @Test fun adjustmentAndDepositAreExcludedFromInvestmentProfit() {
        val deposit = Settlement.adjustCash(initial, 500.toBigDecimal(), origin + 10, false).observe(emptyMap(), origin + 10, true)
        val bought = Settlement.trade(deposit, true, coin, 1.toBigDecimal(), quote, origin + 20, rate = BigDecimal.ZERO)
            .observe(mapOf(coin to quote), origin + 20, true)
        val adjusted = Settlement.adjustCash(bought, 1600.toBigDecimal(), origin + 30, true)
            .observe(mapOf(coin to 140.toBigDecimal()), origin + 30, true)
        val recap = adjusted.recap(7, origin + 30)
        assertEquals("40", recap.profit?.view())
        assertEquals("740", recap.valueChange?.view())
        assertEquals(1, recap.trades)
    }

    @Test fun qrPaymentAndEarnCannotSpendTheSameReservedFundsTwice() {
        val funded = Settlement.trade(initial, true, coin, 5.toBigDecimal(), quote, origin, rate = BigDecimal.ZERO)
        val staked = Settlement.stake(funded, coin, 4.toBigDecimal(), 7, origin)
        val recipient = Portfolio("b", "B")
        val request = PaymentRequest("request", recipient.id, coin, 1.toBigDecimal())
        val ledger = Ledger(listOf(staked, recipient), staked.id, listOf(request))
        val paid = Settlement.pay(ledger, request.id, mapOf(coin to quote), origin + 1)
        assertEquals("0", paid.active.freeUnits(coin).view())
        assertThrows(IllegalArgumentException::class.java) { Settlement.pay(paid, request.id, mapOf(coin to quote), origin + 2) }
        assertThrows(IllegalArgumentException::class.java) { Settlement.claim(paid.active, staked.stakes.single().id, true, origin + 2, quote) }
        val closed = Settlement.claim(paid.active, staked.stakes.single().id, true, origin + 7 * dayMillis, quote)
        assertTrue(closed.freeUnits(coin) > 4.toBigDecimal())
        assertTrue(closed.stakes.isEmpty())
    }

    @Test fun backupRoundTripPreservesReservedCashAndRejectsInvalidOwnership() {
        val open = Settlement.order(initial, true, coin, 2.toBigDecimal(), quote, origin + 1)
        val state = Ledger(listOf(open), open.id)
        val restored = importLedger(exportLedger(state))
        assertEquals(state, restored)
        assertThrows(IllegalArgumentException::class.java) { importLedger(exportLedger(state.copy(selected = "missing"))) }
    }

    @Test fun comparisonUsesSharedObservedWindow() {
        val selected = assets.take(2)
        fun points(start: Int, prices: List<Int>) = prices.mapIndexed { index, price ->
            Observation((index + start) * 3_600_000L, price.toBigDecimal())
        }
        val lines = comparisonSeries(selected, mapOf(selected[0].id to points(0, listOf(10, 50, 60, 40)),
            selected[1].id to points(1, listOf(100, 120, 80))), 1)
        assertEquals(2, lines.size)
        assertEquals(listOf("0", "20", "-20"), lines[0].points.map { it.value.view() })
        assertEquals(lines[0].points.map { it.value.view() }, lines[1].points.map { it.value.view() })
    }

    @Test fun negligibleNegativeReturnDisplaysZeroWithoutAMinus() {
        assertEquals("0.00%", percent("-0.001".toBigDecimal(), "en"))
    }
}
