package app.veltrix.simulation

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DateFormat
import java.util.Date
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private data class Draft(val units: BigDecimal, val price: BigDecimal?, val targetPrice: BigDecimal?, val limit: Boolean,
                         val gross: BigDecimal, val fee: BigDecimal, val created: Long)

@Composable fun Trade(modifier: Modifier, ui: WalletUi, route: Route, back: () -> Unit) {
    val type = route.name
    val deposit = type == "deposit"
    val buy = type == "buy"
    val trade = type == "buy" || type == "sell"
    var asset by remember { mutableStateOf(route.item ?: "bitcoin") }
    var target by remember { mutableStateOf(if (asset == "ethereum") "bitcoin" else "ethereum") }
    var amount by remember { mutableStateOf("") }
    var priceLimit by remember { mutableStateOf("") }
    var counterparty by remember { mutableStateOf("") }
    var fiat by remember { mutableStateOf(buy) }
    var limit by remember { mutableStateOf(false) }
    var exactMax by remember { mutableStateOf<BigDecimal?>(null) }
    var draft by remember { mutableStateOf<Draft?>(null) }
    var saved by remember { mutableStateOf(false) }
    var validation by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val ready = ui.model.readyQuotes()
    val available = when {
        buy -> ui.portfolio.freeCash().ratio(BigDecimal.ONE + defaultFee)
        deposit || type == "receive" -> null
        else -> ui.portfolio.freeUnits(asset)
    }
    val price = if (limit) priceLimit.amount() else ready[asset]
    fun review(): Draft? {
        val typed = amount.amount() ?: return null
        val gross: BigDecimal
        val units: BigDecimal
        if (deposit) { units = typed; gross = typed }
        else {
            val quote = price ?: return null
            units = exactMax ?: if (fiat) typed.ratio(quote).setScale(18, RoundingMode.DOWN) else typed
            gross = (units * quote).settlement()
        }
        val targetPrice = if (type == "swap") ready[target] ?: return null else null
        if (type == "swap" && asset == target || type in listOf("send", "receive") && counterparty.isBlank()) return null
        if (units.signum() <= 0) return null
        val fee = if (trade || type == "swap") gross * defaultFee else BigDecimal.ZERO
        if (buy && gross + fee > ui.portfolio.freeCash() || available != null && !buy && units > available) return null
        return Draft(units, price, targetPrice, limit, gross, fee, System.currentTimeMillis())
    }
    WalletPage(modifier, operation(ui.prefs.language, type), back) {
        when {
            saved -> {
                SurfacePanel {
                    Text(if (limit) ui.t("Limit order placed", "Лимитный ордер создан") else ui.t("Operation saved", "Операция сохранена"),
                        style = MaterialTheme.typography.titleLarge)
                    val confirmed = draft?.let { if (buy) it.gross + it.fee else it.gross - it.fee }
                    LedgerAmount(ui.amount(confirmed))
                    InfoLine(ui.t("Available cash", "Доступные средства"), ui.amount(ui.portfolio.freeCash()))
                }
                Button(back) { Text(ui.t("Done", "Готово")) }
            }
            draft != null -> {
                val confirmed = requireNotNull(draft)
                SurfacePanel {
                    Text(ui.t("Review operation", "Проверка операции"), style = MaterialTheme.typography.titleMedium)
                    InfoLine(ui.t("Amount", "Сумма"), if (ui.prefs.hidden) "••••" else "${confirmed.units.view()} ${if (deposit) "USD" else ticker(asset)}")
                    if (!deposit) InfoLine(ui.t("Price", "Цена"), ui.amount(confirmed.price, false))
                    InfoLine(ui.t("Fee", "Комиссия"), ui.amount(confirmed.fee))
                    val total = if (buy) confirmed.gross + confirmed.fee else confirmed.gross - confirmed.fee
                    InfoLine(ui.t("Total", "Итого"), ui.amount(total))
                    if (confirmed.targetPrice != null) InfoLine(ui.t("You receive", "К получению"),
                        if (ui.prefs.hidden) "••••" else "${total.ratio(confirmed.targetPrice).setScale(18, RoundingMode.DOWN).view()} ${ticker(target)}")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    OutlinedButton({ draft = null; validation = false }, enabled = !ui.busy) { Text(ui.t("Edit", "Изменить")) }
                    Button({
                        if (!deposit && !confirmed.limit && System.currentTimeMillis() - confirmed.created >= 15_000) {
                            draft = null; validation = true; ui.model.refresh()
                        } else ui.model.change({ saved = true }) { state, prices, now ->
                            val p = state.active
                            val updated = when {
                                deposit -> Settlement.adjustCash(p, confirmed.units, now, false)
                                confirmed.limit -> Settlement.order(p, buy, asset, confirmed.units, requireNotNull(confirmed.price), now)
                                else -> {
                                    require(asset in prices)
                                    val quote = requireNotNull(confirmed.price)
                                    when (type) {
                                        "buy", "sell" -> Settlement.trade(p, buy, asset, confirmed.units, quote, now)
                                        "swap" -> {
                                            require(target in prices)
                                            Settlement.swap(p, asset, target, confirmed.units, mapOf(asset to quote, target to requireNotNull(confirmed.targetPrice)), now)
                                        }
                                        else -> Settlement.transfer(p, type == "receive", asset, confirmed.units, quote, now, counterparty.trim())
                                    }
                                }
                            }
                            state.update(updated)
                        }
                    }, enabled = !ui.busy) { Text(ui.t("Confirm", "Подтвердить")) }
                }
            }
            else -> {
                if (!deposit) AssetDropdown(ui, asset) { asset = it; exactMax = null }
                if (type == "swap") AssetDropdown(ui, target, assets.filter { it.id != asset }) { target = it }
                if (trade) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!limit, { limit = false; exactMax = null }, { Text(ui.t("Market", "Рыночный")) })
                    FilterChip(limit, { limit = true; exactMax = null }, { Text(ui.t("Limit", "Лимитный")) })
                    FilterChip(fiat, { fiat = !fiat; amount = ""; exactMax = null }, { Text(if (fiat) "USD" else ticker(asset)) })
                }
                if (limit) DecimalField(priceLimit, { priceLimit = it; exactMax = null }, ui.t("Limit price (USD)", "Лимитная цена (USD)"))
                if (type in listOf("send", "receive")) OutlinedTextField(counterparty, { counterparty = it }, Modifier.fillMaxWidth(),
                    label = { Text(ui.t("Contact label", "Метка контакта")) }, singleLine = true)
                DecimalField(amount, { amount = it; exactMax = null; validation = false }, if (deposit || fiat) "USD" else ticker(asset))
                if (available != null) {
                    InfoLine(ui.t("Available", "Доступно"), if (buy) ui.amount(ui.portfolio.freeCash()) else
                        if (ui.prefs.hidden) "••••" else "${available.view()} ${ticker(asset)}")
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        for (fraction in listOf(25, 50, 75, 100)) OutlinedButton({
                            val portion = available * fraction.toBigDecimal().movePointLeft(2)
                            val fill = if (buy == fiat) portion else if (price == null) null
                                else if (buy) portion.ratio(price) else portion * price
                            if (fill != null) {
                                exactMax = if (!buy && fraction == 100) available else null
                                amount = if (!buy && !fiat && fraction == 100) available.view() else fill.setScale(18, RoundingMode.DOWN).view()
                            }
                        }, enabled = available.signum() > 0 && (buy == fiat || price != null), contentPadding = PaddingValues(horizontal = 9.dp)) {
                            Text(if (fraction == 100) "MAX" else "$fraction%")
                        }
                    }
                }
                if (!deposit && !limit && price == null) TextButton(ui.model::refresh) { Text(ui.t("Refresh current quotes", "Обновить котировки")) }
                if (validation) Text(ui.t("Check the quote and amount, then review again", "Проверьте цену и сумму и повторите проверку заявки"),
                    color = MaterialTheme.colorScheme.error)
                Button({ val result = review(); validation = result == null; draft = result; if (result != null) focus.clearFocus() },
                    enabled = amount.amount() != null && !ui.busy) { Text(ui.t("Continue", "Продолжить")) }
            }
        }
    }
}

@Composable fun ActivityPage(modifier: Modifier, ui: WalletUi, route: Route, open: (Route) -> Unit, back: () -> Unit) {
    val detailed = route.item?.let { target -> ui.ledger.portfolios.firstOrNull { item ->
        item.entries.any { it.id == target } || item.orders.any { it.id == target }
    } }
    val entry = detailed?.entries?.firstOrNull { it.id == route.item }
    val order = detailed?.orders?.firstOrNull { it.id == route.item }
    val corrections = route.name == "adjustments"
    val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale(ui.prefs.language))
    WalletPage(modifier, when {
        route.item != null -> ui.t("Operation details", "Детали операции")
        corrections -> ui.t("Adjustment journal", "Журнал корректировок")
        route.name == "orders" -> ui.t("Limit orders", "Лимитные ордера")
        else -> ui.t("Activity", "История")
    }, back) {
        if (route.item != null) {
            if (entry != null) SurfacePanel {
                Text(ui.entry(entry), style = MaterialTheme.typography.titleMedium)
                LedgerAmount(ui.amount(entry.value))
                InfoLine(ui.t("Quantity", "Количество"), if (ui.prefs.hidden) "••••" else "${entry.units.view()} ${ticker(entry.asset)}")
                InfoLine(ui.t("Fee", "Комиссия"), ui.amount(entry.fee))
                if (entry.profit != null) InfoLine(ui.t("Realized P&L", "Реализованная прибыль"), ui.amount(entry.profit))
                InfoLine(ui.t("Date", "Дата"), date.format(Date(entry.time)))
                if (entry.note.isNotBlank()) Text(entry.note)
            }
            if (order != null) SurfacePanel {
                Text("${ticker(order.asset)} · ${orderState(ui, order.status)}")
                InfoLine(ui.t("Limit price", "Лимитная цена"), ui.amount(order.price, false))
                InfoLine(ui.t("Quantity", "Количество"), if (ui.prefs.hidden) "••••" else order.units.view())
                if (order.status == "open") OutlinedButton({ ui.model.change { state, _, _ ->
                    val owner = state.portfolios.first { p -> p.orders.any { it.id == order.id && it.status == "open" } }
                    state.update(owner.copy(orders = owner.orders.map { if (it.id == order.id) it.copy(status = "cancelled") else it }))
                } }, enabled = !ui.busy) { Text(ui.t("Cancel order", "Отменить ордер")) }
            }
            if (entry == null && order == null) Text(ui.t("Operation unavailable", "Операция недоступна"))
        } else if (route.name == "orders") {
            if (ui.portfolio.orders.isEmpty()) Text(ui.t("No limit orders", "Нет лимитных ордеров"))
            for (item in ui.portfolio.orders.asReversed()) ActionRow("${ticker(item.asset)} · ${orderState(ui, item.status)}", Icons.Outlined.Schedule,
                ui.amount(item.price, false)) { open(Route("activity", item.id)) }
        } else {
            val records = ui.portfolio.entries.filter { (it.type == "adjustment") == corrections }.asReversed()
            if (records.isEmpty()) Text(ui.t("No operations yet", "Операций пока нет"))
            for (item in records) ActionRow("${ui.entry(item)} · ${ticker(item.asset)}", Icons.Outlined.ReceiptLong, ui.amount(item.value)) {
                open(Route("activity", item.id))
            }
        }
    }
}

private fun orderState(ui: WalletUi, state: String) = when (state) {
    "filled" -> ui.t("Filled", "Исполнен")
    "cancelled" -> ui.t("Cancelled", "Отменён")
    else -> ui.t("Open", "Открыт")
}

@Composable fun Earn(modifier: Modifier, ui: WalletUi, back: () -> Unit) {
    var asset by remember { mutableStateOf("ethereum") }
    var term by remember { mutableIntStateOf(0) }
    var amount by remember { mutableStateOf("") }
    val now by produceState(System.currentTimeMillis()) { while (true) { delay(30_000); value = System.currentTimeMillis() } }
    val rate = stakeRates.getValue(asset)
    val requested = amount.amount()
    WalletPage(modifier, "VELTRIX Earn", back) {
        SurfacePanel {
            InfoLine(ui.t("Active positions", "Активные позиции"), ui.portfolio.stakes.size.toString())
            InfoLine(ui.t("Locked value", "Заблокировано"), ui.amount(ui.portfolio.stakes.takeIf { stakes -> stakes.all { it.asset in ui.prices } }
                ?.sumOf { it.units * ui.prices.getValue(it.asset) }))
        }
        for (stake in ui.portfolio.stakes) SurfacePanel {
            val liquid = stake.term == 0 || stake.maturity <= now
            val reward = stake.reward(now)
            InfoLine(ticker(stake.asset), if (ui.prefs.hidden) "••••" else stake.units.view())
            InfoLine(ui.t("Term", "Срок"), if (stake.term == 0) ui.t("Flexible", "Гибкий") else "${stake.term} ${ui.t("days", "дн.")}")
            InfoLine(ui.t("Accrued rewards", "Начислено"), if (ui.prefs.hidden) "••••" else reward.view())
            if (stake.term != 0) InfoLine(ui.t("Maturity", "Конец срока"), DateFormat.getDateInstance(DateFormat.MEDIUM, locale(ui.prefs.language)).format(Date(stake.maturity)))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ ui.model.change { state, prices, timestamp ->
                    state.update(Settlement.claim(state.active, stake.id, false, timestamp, prices[stake.asset]))
                } }, enabled = liquid && reward.signum() > 0 && !ui.busy) { Text(ui.t("Claim", "Начислить")) }
                Button({ ui.model.change { state, prices, timestamp ->
                    state.update(Settlement.claim(state.active, stake.id, true, timestamp, prices[stake.asset]))
                } }, enabled = liquid && !ui.busy) { Text(ui.t("Withdraw", "Вывести")) }
            }
        }
        SurfacePanel {
            AssetDropdown(ui, asset, assets.filter { it.id in stakeRates }) { asset = it }
            Dropdown(ui.t("Term", "Срок"), term.toString(), listOf(0, 7, 30, 90).map {
                it.toString() to if (it == 0) ui.t("Flexible", "Гибкий") else "$it ${ui.t("days", "дн.")}"
            }) { term = it.toInt() }
            InfoLine(ui.t("Educational APY", "Учебный APY"), percent(rate.movePointRight(2), ui.prefs.language))
            val free = ui.portfolio.freeUnits(asset)
            InfoLine(ui.t("Available", "Доступно"), if (ui.prefs.hidden) "••••" else "${free.view()} ${ticker(asset)}")
            DecimalField(amount, { amount = it }, ui.t("Amount", "Количество"))
            if (requested != null) {
                val estimate = (requested * rate * (if (term == 0) 30 else term).toBigDecimal()).ratio(365.toBigDecimal()).setScale(12, RoundingMode.DOWN)
                InfoLine(if (term == 0) ui.t("30-day estimate", "Оценка за 30 дней") else ui.t("At maturity", "К концу срока"),
                    "${estimate.view()} ${ticker(asset)}")
            }
            Button({ ui.model.change({ amount = "" }) { state, _, timestamp -> state.update(Settlement.stake(state.active, asset, requireNotNull(requested), term, timestamp)) } },
                enabled = requested != null && requested >= "0.01".toBigDecimal() && requested <= free && !ui.busy) { Text(ui.t("Stake", "Разместить")) }
        }
        val rewards = ui.portfolio.entries.filter { it.type == "stakeReward" }.asReversed()
        if (rewards.isNotEmpty()) Text(ui.t("Reward history", "История начислений"), style = MaterialTheme.typography.titleMedium)
        for (reward in rewards) InfoLine(ticker(reward.asset), if (ui.prefs.hidden) "••••" else reward.units.view())
    }
}

private const val qrPrefix = "VELTRIX:v1:"

@Composable fun ReceiveQr(modifier: Modifier, ui: WalletUi, back: () -> Unit) {
    var asset by remember { mutableStateOf("bitcoin") }
    var text by remember { mutableStateOf("") }
    var request by remember { mutableStateOf<String?>(null) }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val quote = ui.ledger.requests.firstOrNull { it.id == request }
    WalletPage(modifier, ui.t("Request by QR", "Запрос по QR"), back) {
        AssetDropdown(ui, asset, assets.filter { it.id in setOf("bitcoin", "ethereum", "chainlink", "solana", "tether", "usd-coin") }) { asset = it }
        DecimalField(text, { text = it }, ui.t("Amount", "Количество"))
        val amount = text.amount()
        Button({ val pending = id(); ui.model.change({ request = pending }, notify = false) { state, _, _ ->
            val old = state.requests.filterNot { it.id == request && !it.paid }
            state.copy(requests = old + PaymentRequest(pending, state.selected, asset, requireNotNull(amount)))
        } }, enabled = amount != null && !ui.busy) { Text(ui.t("Generate QR", "Создать QR-код")) }
        if (quote != null) {
            val payload = qrPrefix + quote.id
            val image = remember(payload) { qrBitmap(payload).asImageBitmap() }
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Image(image, ui.t("Payment request QR", "QR-код запроса"), Modifier.size(240.dp)) }
            OutlinedButton({ scope.launch { clipboard.setClipEntry(ClipEntry(android.content.ClipData.newPlainText("VELTRIX", payload))) } }) {
                Text(ui.t("Copy request", "Копировать запрос"))
            }
        }
    }
}

@Composable fun PayQr(modifier: Modifier, ui: WalletUi, raw: String, back: () -> Unit) {
    val key = remember(raw) {
        listOf(qrPrefix, "VELTRIX-TEST:v1:").firstOrNull(raw::startsWith)?.let { prefix ->
            raw.removePrefix(prefix).takeIf { it.length == 36 }?.let { value -> runCatching { UUID.fromString(value).toString() }.getOrNull() }
        }
    }
    val request = ui.ledger.requests.firstOrNull { it.id == key }
    val owner = ui.ledger.portfolios.firstOrNull { it.id == request?.owner }
    WalletPage(modifier, ui.t("QR result", "Результат сканирования"), back) {
        if (request == null) {
            SurfacePanel { Text(if (key == null) raw.take(1024) else ui.t("Request not found in this installation", "Запрос не найден на этом устройстве")) }
        } else SurfacePanel {
            InfoLine(ui.t("Recipient portfolio", "Портфель получателя"), owner?.name ?: "—")
            InfoLine(ui.t("Amount", "Количество"), if (ui.prefs.hidden) "••••" else "${request.units.view()} ${ticker(request.asset)}")
            if (request.paid) Text(ui.t("Request already paid", "Запрос уже оплачен"))
            else if (request.owner == ui.portfolio.id) Text(ui.t("Switch to the sending portfolio", "Переключитесь на портфель отправителя"))
            else Button({ ui.model.change { state, prices, now -> Settlement.pay(state, request.id, prices, now) } },
                enabled = !ui.busy && request.units <= ui.portfolio.freeUnits(request.asset) && request.asset in ui.model.readyQuotes()) {
                Text(ui.t("Confirm local payment", "Подтвердить локальную оплату"))
            }
        }
    }
}

private fun qrBitmap(text: String): Bitmap {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 384, 384)
    val pixels = IntArray(384 * 384) { index -> if (matrix[index % 384, index / 384]) android.graphics.Color.BLACK else android.graphics.Color.WHITE }
    return Bitmap.createBitmap(pixels, 384, 384, Bitmap.Config.ARGB_8888)
}
