import SwiftUI

struct FuturesOrderPanel: View {
    @EnvironmentObject private var model: VeltrixModel
    @Environment(\.veltrixTheme) private var theme
    let pair: PerpetualPair
    let contract: FuturesContract?
    @State private var mode = FuturesMarginMode.isolated
    @State private var leverage = 1
    @State private var quantity = ""
    @FocusState private var editing: Bool

    var body: some View {
        TimelineView(.periodic(from: .now, by: 2)) { context in
            order(at: context.date)
        }
        .toolbar {
            ToolbarItemGroup(placement: .keyboard) {
                Spacer()
                Button("Done") { editing = false }.accessibilityIdentifier("keyboard.done")
            }
        }
    }

    private func order(at date: Date) -> some View {
        let account = model.portfolio.futures ?? FuturesAccount()
        let quotes = model.settlementQuotes
        let balance = try? FuturesTradingEngine.available(in: account, quotes: quotes, at: date)
        let quote = quotes[pair].flatMap { $0.ticker.isFresh(at: date) ? $0 : nil }
        let amount = Display.amount(quantity)
        let notional = quote.flatMap { quote in amount.flatMap { try? quote.usd(MoneyMath.quotedUSD($0, at: quote.last)) } }
        let margin = notional.flatMap { try? MoneyMath.divide($0, Decimal(leverage)) }
        let fee = notional.flatMap { try? MoneyMath.multiply($0, model.fee) }
        let maxLeverage = contract.map { NSDecimalNumber(decimal: min(100, max(1, $0.maximumLeverage))).intValue } ?? 1
        let ready = contract != nil && quote != nil && (amount ?? 0) > 0
        return VStack(alignment: .leading, spacing: 10) {
            Text("Market order").font(.headline)
            Picker("Margin mode", selection: $mode) {
                Text("Isolated").tag(FuturesMarginMode.isolated)
                Text("Cross").tag(FuturesMarginMode.cross)
            }
            .pickerStyle(.segmented)
            Stepper(value: $leverage, in: 1...maxLeverage) {
                LabeledContent("Leverage", value: "\(leverage)×")
            }
            .onChange(of: maxLeverage) { leverage = min(leverage, $0) }
            TextField("Quantity", text: $quantity)
                .keyboardType(.decimalPad)
                .textFieldStyle(.roundedBorder)
                .focused($editing)
                .accessibilityIdentifier("futures.quantity")
            Text(verbatim: pair.base).font(.caption).foregroundStyle(theme.muted)
            LabeledContent("Available margin", value: model.money(balance))
            LabeledContent("Initial margin", value: model.money(margin))
            LabeledContent("Estimated fee", value: model.money(fee, price: true))
            if quote == nil { Text("Futures settlement quote unavailable").foregroundStyle(theme.muted) }
            ViewThatFits(in: .horizontal) {
                HStack {
                    openButton(.long, ready: ready)
                    openButton(.short, ready: ready)
                }
                VStack {
                    openButton(.long, ready: ready)
                    openButton(.short, ready: ready)
                }
            }
        }
        .font(.subheadline.monospacedDigit())
        .panel()
    }

    private func openButton(_ side: FuturesSide, ready: Bool) -> some View {
        Button {
            guard let contract, let value = Display.amount(quantity) else { return }
            let request = FuturesOpenRequest(contract: contract, side: side, mode: mode,
                                             leverage: leverage, quantity: value, feeRate: model.fee)
            if model.execute(.futures(.open(request))) {
                quantity = ""
                editing = false
            }
        } label: {
            Text(LocalizedStringKey(side == .long ? "Open Long" : "Open Short"))
                .padding(.vertical, 4)
                .frame(maxWidth: .infinity)
        }
        .buttonStyle(.bordered)
        .tint(side == .long ? theme.positive : theme.negative)
        .disabled(!ready)
    }
}

struct FuturesPositionsScreen: View {
    @EnvironmentObject private var model: VeltrixModel

    var body: some View {
        PageScroll(spacing: 12) {
            if let account = model.portfolio.futures, !account.positions.isEmpty {
                ForEach(account.positions.values.sorted { $0.pair.rawValue < $1.pair.rawValue }) { position in
                    FuturesPositionPanel(position: position, account: account)
                }
            } else {
                EmptyPanel(icon: "chart.bar.xaxis", title: "No open futures positions",
                           detail: "Open a position from the futures market.")
            }
        }
        .navigationTitle("Futures positions")
        .navigationBarTitleDisplayMode(.inline)
    }
}

private struct FuturesPositionPanel: View {
    private enum Action: String, Identifiable {
        case close, partial, protection, margin
        var id: String { rawValue }
    }

    @EnvironmentObject private var model: VeltrixModel
    let position: FuturesPosition
    let account: FuturesAccount
    @State private var action: Action?

    var body: some View {
        TimelineView(.periodic(from: .now, by: 2)) { context in
            let mark = model.perpetualQuotes[position.pair].flatMap { $0.isFresh(at: context.date) ? $0.mark : nil }
            let settlement = mark.flatMap { _ in model.settlementQuotes[position.pair] }
            let pnl = settlement.flatMap { try? position.unrealized(at: $0) }
            let roe = settlement.flatMap { try? position.roe(at: $0) }
            let liquidation = settlement.flatMap { _ in
                try? FuturesTradingEngine.liquidationPrice(for: position, account: account,
                                                           quotes: model.settlementQuotes, at: context.date)
            }
            VStack(alignment: .leading, spacing: 8) {
                HStack {
                    Text(verbatim: position.pair.title).font(.headline)
                    Spacer()
                    Text(LocalizedStringKey(position.side == .long ? "Long" : "Short"))
                    Text(LocalizedStringKey(position.mode == .isolated ? "Isolated" : "Cross"))
                    Text(verbatim: "\(position.leverage)×")
                }
                LabeledContent("Quantity", value: model.units(position.quantity) + " " + position.pair.base)
                LabeledContent("Unrealized P&L", value: model.money(pnl))
                LabeledContent("ROE", value: Display.percent(roe))
                LabeledContent("Used margin", value: model.money(position.margin))
                LabeledContent("Entry price", value: price(position.entryPrice))
                LabeledContent("Mark price", value: price(mark))
                LabeledContent("Liquidation price", value: price(liquidation))
                LabeledContent("Take Profit", value: price(position.takeProfit))
                LabeledContent("Stop Loss", value: price(position.stopLoss))
                Menu("Manage position") {
                    Button("Close position") { action = .close }
                    Button("Partial close") { action = .partial }
                    Button("Edit TP/SL") { action = .protection }
                    if position.mode == .isolated { Button("Add margin") { action = .margin } }
                }
                .disabled(settlement == nil)
            }
            .font(.subheadline.monospacedDigit())
            .panel()
        }
        .sheet(item: $action) { selected in
            form(selected)
        }
    }

    private func form(_ action: Action) -> some View {
        let title: LocalizedStringKey
        let input: LocalizedStringKey?
        switch action {
        case .close:
            title = "Close position"
            input = nil
        case .partial:
            title = "Partial close"
            input = "Quantity"
        case .margin:
            title = "Add margin"
            input = "Amount"
        case .protection:
            title = "Edit TP/SL"
            input = "Take Profit"
        }
        return FuturesPositionForm(title: title, input: input, protects: action == .protection,
                                   position: position) { amount, stop in
            let command: FuturesAction
            switch action {
            case .close: command = .close(position.pair, quantity: nil)
            case .partial:
                guard let amount else { return false }
                command = .close(position.pair, quantity: amount)
            case .margin:
                guard let amount else { return false }
                command = .addMargin(position.pair, amount)
            case .protection:
                command = .protect(position.pair, takeProfit: amount, stopLoss: stop)
            }
            guard model.portfolio.futures?.positions[position.pair]?.id == position.id else {
                model.error = Display.error(SimulationError.missingRecord)
                return false
            }
            return model.execute(.futures(command))
        }
    }

    private func price(_ value: Decimal?) -> String {
        value.map { Display.number($0, maximum: 8) + " USDT" } ?? "—"
    }
}

private struct FuturesPositionForm: View {
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject private var model: VeltrixModel
    let title: LocalizedStringKey
    let input: LocalizedStringKey?
    let protects: Bool
    let position: FuturesPosition
    let save: (Decimal?, Decimal?) -> Bool
    @State private var amount = ""
    @State private var stopLoss = ""
    @State private var error: String?

    var body: some View {
        NavigationStack {
            PageScroll {
                Text(verbatim: position.pair.title).font(.headline)
                if let input {
                    TextField(input, text: $amount).keyboardType(.decimalPad).textFieldStyle(.roundedBorder)
                }
                if protects {
                    TextField("Stop Loss", text: $stopLoss).keyboardType(.decimalPad).textFieldStyle(.roundedBorder)
                }
                Button("Confirm") {
                    let value = Display.amount(amount)
                    let stop = Display.amount(stopLoss)
                    guard (amount.isEmpty || value != nil), (stopLoss.isEmpty || stop != nil),
                          input == nil || protects || value != nil else {
                        error = Display.error(SimulationError.invalidAmount)
                        return
                    }
                    if save(value, stop) {
                        dismiss()
                    } else {
                        error = model.error
                        model.error = nil
                    }
                }
                .buttonStyle(PrimaryButtonStyle())
            }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
            }
            .dismissibleKeyboard()
            .alert("VELTRIX", isPresented: .init(get: { error != nil }, set: { if !$0 { error = nil } })) {
                Button("OK", role: .cancel) { error = nil }
            } message: { Text(verbatim: error ?? "") }
        }
        .onAppear {
            if protects {
                amount = position.takeProfit.map(Display.input) ?? ""
                stopLoss = position.stopLoss.map(Display.input) ?? ""
            }
        }
    }
}
