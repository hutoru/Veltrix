package app.veltrix.simulation

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import java.math.BigDecimal

private data class Design(val label: String, val group: Int, val start: Long, val end: Long, val texture: Int = 0)
private val designs = listOf(
    Design("Classic", 0, 0xFF30333D, 0xFF12141B), Design("Gold", 0, 0xFF997544, 0xFF342215, 1),
    Design("Platinum", 0, 0xFF667382, 0xFF242B36, 1), Design("Signature", 0, 0xFF35383C, 0xFF0E0F11),
    Design("Infinite", 0, 0xFF383E43, 0xFF08090C, 2), Design("Standard", 1, 0xFF435466, 0xFF172835, 2),
    Design("Gold", 1, 0xFFBA8747, 0xFF3D231A, 2), Design("Platinum", 1, 0xFF8B96A2, 0xFF293037, 1),
    Design("World", 1, 0xFF4F5357, 0xFF151719, 2), Design("World Elite", 1, 0xFF34383C, 0xFF08090A, 3),
    Design("Green", 2, 0xFF267957, 0xFF0D3328, 2), Design("Gold", 2, 0xFF9B7244, 0xFF49321E, 2),
    Design("Platinum", 2, 0xFF738888, 0xFF313B46, 2), Design("Centurion", 2, 0xFF383C42, 0xFF17181B, 2),
    Design("Black Titanium", 3, 0xFF35353B, 0xFF101015, 1), Design("Carbon Fiber", 3, 0xFF282D32, 0xFF101418, 3),
    Design("Royal Gold", 3, 0xFFBA8642, 0xFF503014, 1), Design("Brushed Silver", 3, 0xFF818C97, 0xFF3C4352, 1),
    Design("Ceramic White", 3, 0xFFFCFBFA, 0xFFB7B6C2), Design("Crystal Glass", 3, 0xFF457781, 0xFF202846, 2),
    Design("Holographic", 3, 0xFF565960, 0xFF202124, 4), Design("Custom Edition", 3, 0xFF42404A, 0xFF17161C)
)

private val editions = listOf("Visa", "Mastercard", "American Express", "VELTRIX")
private val customTints = linkedMapOf("Graphite" to 0xFF42404AL, "Ocean" to 0xFF315576L, "Jade" to 0xFF356F65L, "Gold" to 0xFF8D6233L)

@Composable fun Cards(modifier: Modifier, ui: WalletUi, back: () -> Unit, open: (Route) -> Unit) {
    var design by remember { mutableIntStateOf(14) }
    var name by remember { mutableStateOf("") }
    WalletPage(modifier, "Card Studio", back) {
        val cards = ui.portfolio.cards.sortedByDescending { it.id == ui.portfolio.primaryCard }
        for (card in cards) {
            ActionRow(card.name, if (card.frozen) Icons.Outlined.Lock else Icons.Outlined.CreditCard,
                ui.amount(card.balance)) { open(Route("card", card.id)) }
        }
        Text(ui.t("Create card", "Создать карту"), style = MaterialTheme.typography.titleMedium)
        CardArt(Card("", name.ifBlank { "VELTRIX" }, design), ui)
        DesignPicker(ui, design) { design = it }
        OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text(ui.t("Card name", "Название карты")) }, singleLine = true)
        Button({
            val id = id()
            ui.model.change({ open(Route("card", id)) }, notify = false) { state, _, _ ->
                val p = state.active
                state.update(p.copy(cards = p.cards + Card(id, name.trim(), design), primaryCard = p.primaryCard ?: id))
            }
        }, enabled = name.isNotBlank() && !ui.busy) { Text(ui.t("Create", "Создать")) }
    }
}

@Composable private fun DesignPicker(ui: WalletUi, value: Int, select: (Int) -> Unit) {
    val options = designs.mapIndexed { index, design -> index.toString() to "${editions[design.group]} · ${design.label}" }
    Dropdown(ui.t("Design", "Дизайн"), value.toString(), options) { select(it.toInt()) }
}

@Composable fun CardDetail(modifier: Modifier, ui: WalletUi, id: String, back: () -> Unit) {
    val card = ui.portfolio.cards.firstOrNull { it.id == id }
    if (card == null) {
        WalletPage(modifier, "Card Studio", back) { Text(ui.t("Card unavailable", "Карта недоступна")) }
        return
    }
    var design by remember(card.id) { mutableIntStateOf(card.design) }
    var tint by remember(card.id) { mutableStateOf(customTints.entries.firstOrNull { it.value == card.tint }?.key ?: "Graphite") }
    var name by remember(card.id) { mutableStateOf(card.name) }
    var limit by remember(card.id) { mutableStateOf(card.limit?.view().orEmpty()) }
    var amount by remember { mutableStateOf("") }
    var merchant by remember { mutableStateOf("") }
    var subscriptions by remember { mutableStateOf(false) }
    var recurring by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    fun updateCard(change: (Card) -> Card) {
        ui.model.change(notify = false) { state, _, _ ->
            state.update(state.active.copy(cards = state.active.cards.map { if (it.id == id) change(it) else it }))
        }
    }
    WalletPage(modifier, card.name, back) {
        CardArt(card.copy(name = name.ifBlank { card.name }, design = design, tint = if (design == designs.lastIndex) customTints[tint] else null), ui)
        SurfacePanel {
            DesignPicker(ui, design) { design = it }
            if (design == designs.lastIndex) Dropdown(ui.t("Color", "Цвет"), tint, customTints.keys.map { it to it }) { tint = it }
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text(ui.t("Card name", "Название карты")) }, singleLine = true)
            DecimalField(limit, { limit = it }, ui.t("Payment limit (USD)", "Лимит платежа (USD)"))
            val allowed = limit.amount()
            Button({ updateCard { it.copy(name = name.trim(), design = design, limit = allowed, tint = if (design == designs.lastIndex) customTints[tint] else null) } },
                enabled = !ui.busy && name.isNotBlank() && (allowed != null || limit.isBlank())) { Text(ui.t("Save card", "Сохранить карту")) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ updateCard { it.copy(frozen = !it.frozen) } }, enabled = !ui.busy) { Text(if (card.frozen) ui.t("Unfreeze", "Разморозить") else ui.t("Freeze", "Заморозить")) }
                TextButton({ ui.model.change(notify = false) { state, _, _ -> state.update(state.active.copy(primaryCard = id)) } },
                    enabled = ui.portfolio.primaryCard != id && !ui.busy) { Text(ui.t("Make primary", "Сделать основной")) }
            }
        }
        SurfacePanel {
            DecimalField(amount, { amount = it }, ui.t("Amount (USD)", "Сумма (USD)"))
            val entered = amount.amount()
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ ui.model.change({ amount = "" }) { state, _, now -> state.update(Settlement.cardMoney(state.active, id, requireNotNull(entered), true, now)) } },
                    enabled = !ui.busy && entered != null && !card.frozen && entered <= ui.portfolio.freeCash()) { Text(ui.t("Top up", "Пополнить")) }
                OutlinedButton({ ui.model.change({ amount = "" }) { state, _, now -> state.update(Settlement.cardMoney(state.active, id, requireNotNull(entered), false, now)) } },
                    enabled = !ui.busy && entered != null && entered <= card.balance) { Text(ui.t("Return funds", "Вернуть средства")) }
            }
            OutlinedTextField(merchant, { merchant = it }, Modifier.fillMaxWidth(), label = { Text(ui.t("Merchant", "Продавец")) }, singleLine = true)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(recurring, { recurring = it }); Text(ui.t("Subscription payment", "Платёж по подписке"))
            }
            Button({ ui.model.change({ amount = ""; merchant = "" }) { state, _, now ->
                state.update(Settlement.cardPayment(state.active, id, requireNotNull(entered), merchant.trim(), now, recurring))
            } }, enabled = entered != null && !ui.busy && !card.frozen && merchant.isNotBlank() && entered <= card.balance &&
                (card.limit == null || entered <= card.limit)) { Text(ui.t("Record local payment", "Записать локальный платёж")) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(ui.t("Card history", "История карты"), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            FilterChip(subscriptions, { subscriptions = !subscriptions }, { Text(ui.t("Subscriptions", "Подписки")) })
        }
        for (entry in ui.portfolio.entries.filter { it.cardId == id && (!subscriptions || it.recurring) }.asReversed()) SurfacePanel {
            InfoLine(ui.entry(entry), ui.amount(entry.value))
            if (entry.note.isNotBlank()) Text(entry.note)
            if (entry.type == "cardPayment" && ui.portfolio.entries.none { it.reference == entry.id && it.type == "refund" }) {
                TextButton({ ui.model.change { state, _, now -> state.update(Settlement.cardRefund(state.active, id, entry.id, now)) } },
                    enabled = !ui.busy) { Text(ui.t("Refund", "Возврат")) }
            }
        }
        TextButton({ confirmDelete = true }, enabled = card.balance.signum() == 0 && !ui.busy) { Text(ui.t("Delete card", "Удалить карту")) }
    }
    if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false }, title = { Text(ui.t("Delete card?", "Удалить карту?")) },
        confirmButton = { TextButton({
            confirmDelete = false
            ui.model.change(back, notify = false) { state, _, _ ->
                val p = state.active
                require(p.cards.first { it.id == id }.balance.signum() == 0)
                val remaining = p.cards.filterNot { it.id == id }
                state.update(p.copy(cards = remaining, primaryCard = if (p.primaryCard == id) remaining.firstOrNull()?.id else p.primaryCard))
            }
        }) { Text(ui.t("Delete", "Удалить")) } },
        dismissButton = { TextButton({ confirmDelete = false }) { Text(ui.t("Cancel", "Отмена")) } })
}

@Composable private fun CardArt(card: Card, ui: WalletUi) {
    val finish = designs[card.design]
    val ink = if (card.design == 18) Color(0xFF151619) else Color.White
    val hues = if (finish.texture == 4) listOf(Color(0xFF435F72), Color(0xFF687D77), Color(0xFF876C51), Color(finish.end))
        else listOf(Color(card.tint ?: finish.start), Color(finish.end))
    Box(Modifier.fillMaxWidth().aspectRatio(1.75f).clip(RoundedCornerShape(22.dp)).background(Brush.linearGradient(hues))) {
        if (finish.texture != 0) Canvas(Modifier.matchParentSize()) {
            val step = if (finish.texture == 1) 4.dp.toPx() else 11.dp.toPx()
            var y = 0f
            while (y < size.height + size.width) {
                if (finish.texture == 3) {
                    drawLine(Color.White.copy(alpha = 0.045f), Offset(0f, y), Offset(size.width, y - size.width), 4.dp.toPx())
                    drawLine(Color.Black.copy(alpha = 0.21f), Offset(0f, y - size.width), Offset(size.width, y), 2.dp.toPx())
                } else drawLine(Color.White.copy(alpha = if (finish.texture == 1) 0.065f else 0.055f),
                    Offset(0f, y), Offset(size.width, y - if (finish.texture == 1) 0f else size.width), 1.dp.toPx())
                y += step
            }
        }
        Column(Modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("VELTRIX", color = ink, style = MaterialTheme.typography.titleMedium, fontFamily = if (finish.group == 2) FontFamily.Serif else FontFamily.Default)
                Spacer(Modifier.weight(1f))
                Icon(painterResource(R.drawable.notification_mark), null, Modifier.size(27.dp), tint = ink)
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f)) {
                    Text(card.name, color = ink, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                    Text(ui.amount(card.balance), color = ink, fontFamily = FontFamily.Monospace, maxLines = 1)
                }
                Text(finish.label, color = ink, style = MaterialTheme.typography.labelSmall, maxLines = 1)
            }
        }
    }
}
