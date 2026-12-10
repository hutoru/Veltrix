import SwiftUI

extension OperationKind {
    var title: LocalizedStringKey {
        switch self {
        case .buy: return "Purchase"
        case .sell: return "Sale"
        case .swap: return "Exchange"
        case .send: return "Send"
        case .receive: return "Receive"
        case .deposit: return "Deposit"
        case .adjustment: return "Adjustment"
        case .cardTopUp: return "Card top-up"
        case .cardReturn: return "Card funds returned"
        case .qrPayment: return "QR payment"
        case .cardPayment: return "Card payment"
        case .refund: return "Refund"
        case .stakeReward: return "Staking reward"
        case .accountTransfer: return "Internal transfer"
        case .futuresOpen: return "Futures position opened"
        case .futuresClose: return "Futures position closed"
        case .futuresLiquidation: return "Futures liquidation"
        case .futuresStopLoss: return "Stop Loss executed"
        case .futuresTakeProfit: return "Take Profit executed"
        case .futuresMargin: return "Futures margin added"
        }
    }

    var icon: String {
        switch self {
        case .buy: return "plus.circle"
        case .sell: return "minus.circle"
        case .swap: return "arrow.left.arrow.right"
        case .send: return "arrow.up.right"
        case .receive: return "arrow.down.left"
        case .deposit: return "tray.and.arrow.down"
        case .adjustment: return "slider.horizontal.3"
        case .cardTopUp: return "creditcard.and.123"
        case .cardReturn: return "arrow.uturn.left"
        case .qrPayment: return "qrcode"
        case .cardPayment: return "creditcard"
        case .refund: return "arrow.counterclockwise"
        case .stakeReward: return "chart.bar.xaxis"
        case .accountTransfer: return "arrow.left.arrow.right"
        case .futuresOpen: return "plus.circle"
        case .futuresClose: return "minus.circle"
        case .futuresLiquidation, .futuresStopLoss: return "exclamationmark.circle"
        case .futuresTakeProfit: return "checkmark.circle"
        case .futuresMargin: return "shield.lefthalf.filled"
        }
    }

    var localized: String {
        switch self {
        case .buy: return L.text("Purchase")
        case .sell: return L.text("Sale")
        case .swap: return L.text("Exchange")
        case .cardTopUp: return L.text("Card top-up")
        case .cardReturn: return L.text("Card funds returned")
        case .qrPayment: return L.text("QR payment")
        case .cardPayment: return L.text("Card payment")
        case .stakeReward: return L.text("Staking reward")
        case .accountTransfer: return L.text("Internal transfer")
        case .futuresOpen: return L.text("Futures position opened")
        case .futuresClose: return L.text("Futures position closed")
        case .futuresLiquidation: return L.text("Futures liquidation")
        case .futuresStopLoss: return L.text("Stop Loss executed")
        case .futuresTakeProfit: return L.text("Take Profit executed")
        case .futuresMargin: return L.text("Futures margin added")
        default: return L.text(rawValue.capitalized)
        }
    }
}

struct ActivityScreen: View {
    @Environment(\.veltrixTheme) private var theme
    private enum Category: String, CaseIterable {
        case trades, transfers, cards

        var title: LocalizedStringKey {
            switch self {
            case .trades: return "Trades"
            case .transfers: return "Transfers"
            case .cards: return "Cards"
            }
        }

        func includes(_ kind: OperationKind) -> Bool {
            switch self {
            case .trades:
                return [.buy, .sell, .swap, .futuresOpen, .futuresClose, .futuresLiquidation,
                        .futuresStopLoss, .futuresTakeProfit, .futuresMargin].contains(kind)
            case .transfers: return [.send, .receive, .deposit, .qrPayment, .stakeReward, .accountTransfer].contains(kind)
            case .cards: return [.cardTopUp, .cardReturn, .cardPayment, .refund].contains(kind)
            }
        }
    }

    var adjustmentsOnly = false
    @EnvironmentObject private var model: VeltrixModel
    @State private var showOrders: Bool

    init(adjustmentsOnly: Bool = false, showOrders: Bool = false) {
        self.adjustmentsOnly = adjustmentsOnly
        _showOrders = State(initialValue: showOrders)
    }
    @State private var query = ""
    @State private var category: Category?
    @State private var status: OrderStatus?
    @State private var assetID: String?
    @State private var dateFilter = false
    @State private var startDate = Calendar.current.startOfDay(for:
        Calendar.current.date(byAdding: .day, value: -30, to: .now) ?? .now)
    @State private var endDate = Calendar.current.startOfDay(for: .now)
    @State private var descending = true
    @State private var cancelOrder: LimitOrder?

    var body: some View {
        PageScroll {
            if adjustmentsOnly {
                Text("Adjustment journal").font(.largeTitle.weight(.semibold)).accessibilityAddTraits(.isHeader)
            } else {
                PageHeader(title: "Activity", detail: "Transactions and open orders") { EmptyView() }
                Picker("Activity view", selection: $showOrders) {
                    Text("Transactions").tag(false)
                    Text("Orders").tag(true)
                }
                .pickerStyle(.segmented)
            }
            HStack(spacing: 9) {
                Image(systemName: "magnifyingglass").foregroundStyle(theme.muted)
                TextField("Search activity", text: $query).textInputAutocapitalization(.never).autocorrectionDisabled()
                if !query.isEmpty {
                    Button { query = "" } label: { Image(systemName: "xmark.circle.fill") }.accessibilityLabel(Text("Clear search"))
                }
            }
            .panel(padding: 12)
            filters
            if dateFilter {
                DatePicker("From", selection: $startDate, in: ...endDate, displayedComponents: .date)
                DatePicker("To", selection: $endDate, in: startDate...max(endDate, .now), displayedComponents: .date)
            }
            if showOrders { orders } else { transactions }
        }
        .scrollDismissesKeyboard(.interactively)
        .onChange(of: showOrders) { _ in query = "" }
        .confirmationDialog("Cancel limit order?", isPresented: .init(get: { cancelOrder != nil }, set: { if !$0 { cancelOrder = nil } }),
                            titleVisibility: .visible, presenting: cancelOrder) { order in
            Button("Cancel order", role: .destructive) { _ = model.execute(.cancel(order.id)); cancelOrder = nil }
            Button("Keep order", role: .cancel) { cancelOrder = nil }
        } message: { _ in Text("Reserved funds or assets will become available again.") }
    }

    private var filters: some View {
        HStack {
            Menu {
                if showOrders {
                    Picker("Status", selection: $status) {
                        Text("All").tag(OrderStatus?.none)
                        ForEach([OrderStatus.open, .filled, .cancelled], id: \.self) { value in
                            Text(value.title).tag(Optional(value))
                        }
                    }
                } else if !adjustmentsOnly {
                    Picker("Category", selection: $category) {
                        Text("All").tag(Category?.none)
                        ForEach(Category.allCases, id: \.self) { value in
                            Text(value.title).tag(Optional(value))
                        }
                    }
                }
                Picker("Asset", selection: $assetID) {
                    Text("All assets").tag(nil as String?)
                    ForEach(activityAssetIDs, id: \.self) { id in
                        Text(verbatim: Asset.ticker(id)).tag(Optional(id))
                    }
                }
                Toggle("Filter by date", isOn: $dateFilter)
            } label: {
                Label(filterTitle, systemImage: "line.3.horizontal.decrease.circle")
                    .font(.caption.weight(.semibold))
                    .frame(minHeight: 35)
            }
            Spacer()
            Button {
                descending.toggle()
            } label: { Label(descending ? "Newest first" : "Oldest first", systemImage: "arrow.up.arrow.down") }
                .font(.caption.weight(.semibold))
        }
    }

    private var filterTitle: LocalizedStringKey {
        if showOrders { return status?.title ?? "All statuses" }
        return category?.title ?? "All categories"
    }

    private var transactions: some View {
        let entries = model.portfolio.entries.filter {
            ($0.kind == .adjustment) == adjustmentsOnly &&
            (category?.includes($0.kind) ?? true) &&
            (assetID == nil || $0.asset == assetID || $0.counterAsset == assetID) &&
            includes($0.date) &&
            matches([$0.kind.localized, Asset.ticker($0.asset), model.hide ? "" : $0.note,
                     $0.counterAsset.map(Asset.ticker) ?? ""])
        }
        let groups = Dictionary(grouping: entries) { Calendar.current.startOfDay(for: $0.date) }
        return LazyVStack(alignment: .leading, spacing: 16) {
            if !adjustmentsOnly && model.portfolio.entries.contains(where: { $0.kind == .cardPayment }) {
                DisclosureGroup("Card spending") { spending }
                    .font(.subheadline.weight(.medium))
            }
            if entries.isEmpty {
                EmptyPanel(icon: "clock.arrow.circlepath", title: "No transactions found",
                           detail: "Completed operations appear here.")
            } else {
                ForEach(groups.keys.sorted(by: descending ? (>) : (<)), id: \.self) { day in
                    VStack(alignment: .leading, spacing: 8) {
                        Text(day, style: .date).font(.subheadline.weight(.semibold)).foregroundStyle(theme.muted)
                        LazyVStack(spacing: 6) {
                            ForEach(sortedEntries(groups[day] ?? [])) { entry in
                                NavigationLink {
                                    EntryScreen(entry: entry)
                                } label: { EntryRow(entry: entry).padding(.horizontal, 12)
                                    .background(theme.surface, in: RoundedRectangle(cornerRadius: 15)) }
                                .buttonStyle(.plain)
                            }
                        }
                    }
                }
            }
        }
    }

    private var orders: some View {
        let matches = model.portfolio.orders.filter { order in
            (status == nil || order.status == status) &&
            (assetID == nil || order.asset == assetID) &&
            includes(order.date) &&
            self.matches([Asset.ticker(order.asset), order.side.rawValue, order.status.rawValue,
                          L.text(order.side == .buy ? "Purchase" : "Sale"), L.text(order.status.rawValue.capitalized)])
        }
        return VStack(alignment: .leading, spacing: 13) {
            if matches.isEmpty {
                EmptyPanel(icon: "list.bullet.rectangle", title: "No orders found",
                           detail: "Market trades are in Transactions. Limit orders appear here.")
            }
            ForEach(matches.sorted { descending ? $0.date > $1.date : $0.date < $1.date }) { order in
                VStack(alignment: .leading, spacing: 10) {
                    HStack {
                        Label(order.side == .buy ? "Purchase" : "Sale", systemImage: order.side == .buy ? "plus.circle" : "minus.circle")
                            .font(.headline)
                        Text(verbatim: Asset.ticker(order.asset)).font(.subheadline.monospaced())
                        Spacer()
                        Text(order.status.title).font(.caption.weight(.semibold)).foregroundStyle(theme.highlight)
                    }
                    LabeledContent("Quantity", value: model.units(order.units))
                    LabeledContent("Limit price", value: model.money(order.limit, privateValue: false, price: true))
                    if let filled = order.filledPrice {
                        LabeledContent("Fill price", value: model.money(filled, privateValue: false, price: true))
                    }
                    Text(order.date.formatted(date: .abbreviated, time: .shortened))
                        .font(.caption).foregroundStyle(theme.muted)
                    if let closed = order.closedAt {
                        Text("Closed · \(closed.formatted(date: .abbreviated, time: .shortened))")
                            .font(.caption).foregroundStyle(theme.muted)
                    }
                    if order.status == .open {
                        Button("Cancel order", role: .destructive) { cancelOrder = order }
                            .buttonStyle(.bordered)
                    }
                }
                .font(.footnote)
                .panel()
            }
        }
    }

    private var spending: some View {
        let payments = model.portfolio.entries.filter { $0.kind == .cardPayment }
        let refunds = model.portfolio.entries.filter { $0.kind == .refund }
        let paid = try? payments.map(\.amount).reduce(Decimal.zero, MoneyMath.add)
        let refunded = try? refunds.map(\.amount).reduce(Decimal.zero, MoneyMath.add)
        return VStack(alignment: .leading, spacing: 7) {
            LabeledContent("Payments", value: model.money(paid))
            LabeledContent("Refunds", value: model.money(refunded))
        }
        .font(.footnote)
        .panel()
    }

    private var activityAssetIDs: [String] {
        let entries = model.portfolio.entries.filter { ($0.kind == .adjustment) == adjustmentsOnly }
        let traded = entries.flatMap { [$0.asset] + ($0.counterAsset.map { [$0] } ?? []) }
        let ordered = adjustmentsOnly ? [] : model.portfolio.orders.map(\.asset)
        return Set(traded + ordered).sorted { Asset.ticker($0) < Asset.ticker($1) }
    }

    private func includes(_ date: Date) -> Bool {
        guard dateFilter else { return true }
        let calendar = Calendar.current
        let day = calendar.startOfDay(for: date)
        return day >= calendar.startOfDay(for: startDate) && day <= calendar.startOfDay(for: endDate)
    }

    private func matches(_ terms: [String]) -> Bool {
        let value = query.trimmingCharacters(in: .whitespacesAndNewlines)
        return value.isEmpty || terms.contains { $0.localizedCaseInsensitiveContains(value) }
    }

    private func sortedEntries(_ entries: [Entry]) -> [Entry] {
        entries.sorted { descending ? $0.date > $1.date : $0.date < $1.date }
    }
}

struct EntryRow: View {
    @Environment(\.veltrixTheme) private var theme
    @EnvironmentObject private var model: VeltrixModel
    let entry: Entry

    var body: some View {
        HStack(spacing: 10) {
            if let asset = Asset.catalog.first(where: { $0.id == entry.asset }) {
                CoinIcon(asset: asset, url: model.quotes[asset.id]?.image, size: 36)
            } else {
                Image(systemName: entry.kind.icon)
                    .font(.subheadline.weight(.semibold)).foregroundStyle(theme.highlight)
                    .frame(width: 36, height: 36).background(theme.accent.opacity(0.12), in: Circle())
            }
            VStack(alignment: .leading, spacing: 4) {
                Text(entry.kind.title).font(.subheadline.weight(.semibold)).lineLimit(1)
                Text(verbatim: assetLabel + " · " + entry.date.formatted(date: .omitted, time: .shortened))
                    .font(.caption2).foregroundStyle(theme.muted).lineLimit(1)
            }
            Spacer(minLength: 5)
            VStack(alignment: .trailing, spacing: 4) {
                Text(verbatim: entry.asset == "USD" ? model.money(entry.amount) :
                      "\(model.units(entry.amount)) \(Asset.ticker(entry.asset))")
                    .font(.subheadline.weight(.semibold).monospacedDigit()).foregroundStyle(amountColor)
                if let usd = entry.usd, entry.asset != "USD" {
                    Text(verbatim: model.money(usd)).font(.caption2).foregroundStyle(theme.muted)
                }
            }
            .lineLimit(1).minimumScaleFactor(0.52)
        }
        .frame(minHeight: 52)
        .contentShape(Rectangle())
        .accessibilityIdentifier("activity." + entry.kind.rawValue)
    }

    private var assetLabel: String {
        let symbol = Asset.ticker(entry.asset)
        return entry.counterAsset.map { symbol + "/" + Asset.ticker($0) } ?? symbol
    }

    private var amountColor: Color {
        switch entry.kind {
        case .buy, .receive, .deposit, .refund, .stakeReward: return theme.positive
        case .sell, .send, .cardPayment, .qrPayment: return theme.negative
        default: return .primary
        }
    }
}

struct EntryScreen: View {
    @Environment(\.veltrixTheme) private var theme
    @EnvironmentObject private var model: VeltrixModel
    let entry: Entry
    @State private var refund = false

    var body: some View {
        PageScroll {
            PageHeader(title: entry.kind.title, detail: "Operation details") { EmptyView() }
            VStack(alignment: .leading, spacing: 16) {
                LabeledContent("Amount", value: summary)
                LabeledContent("Date", value: entry.date.formatted(date: .abbreviated, time: .standard))
                if let source = entry.sourceAccount {
                    LabeledContent("From account", value: L.text(source.title))
                }
                if let destination = entry.destinationAccount {
                    LabeledContent("To account", value: L.text(destination.title))
                }
                if let side = entry.futuresSide {
                    LabeledContent("Position side", value: L.text(side == .long ? "Long" : "Short"))
                }
                if let usd = entry.usd, entry.asset != "USD" { LabeledContent("Value", value: model.money(usd)) }
                if entry.fee != 0 { LabeledContent("Fee", value: model.money(entry.fee, price: true)) }
                if let profit = entry.profit { LabeledContent("Realized P&L", value: model.money(profit)) }
                if let other = entry.counterAmount, let asset = entry.counterAsset {
                    LabeledContent("Receive asset", value: "\(model.units(other)) \(Asset.ticker(asset))")
                }
                if entry.cardSubscription == true {
                    LabeledContent("Payment type") { Text("Subscription payment") }
                }
                if !entry.note.isEmpty {
                    LabeledContent("Details") { Text(verbatim: entry.note).textSelection(.enabled) }
                }
            }
            .font(.subheadline)
            .panel()
            if entry.kind == .cardPayment, let card = entry.cardID, model.cards.contains(where: { $0.id == card }) {
                if model.portfolio.entries.contains(where: { $0.reference == entry.id }) {
                    Label("Refunded", systemImage: "checkmark.circle").foregroundStyle(theme.positive)
                } else {
                    Button("Refund payment") { refund = true }.buttonStyle(PrimaryButtonStyle())
                }
            }
            if !model.hide {
                ShareLink(item: "VELTRIX · \(entry.kind.localized) · \(summary) · \(entry.date.formatted())") {
                    Label("Share operation", systemImage: "square.and.arrow.up")
                }
                .buttonStyle(.bordered)
            }
        }
        .navigationTitle("Operation details")
        .navigationBarTitleDisplayMode(.inline)
        .confirmationDialog("Refund card payment?", isPresented: $refund, titleVisibility: .visible) {
            if let card = entry.cardID {
                Button("Refund") { _ = model.execute(.refund(card, entry.id)) }
            }
            Button("Cancel", role: .cancel) {}
        }
    }

    private var summary: String {
        entry.asset == "USD" ? model.money(entry.amount) : "\(model.units(entry.amount)) \(Asset.ticker(entry.asset))"
    }
}

extension OrderStatus {
    var title: LocalizedStringKey {
        switch self {
        case .open: return "Open"
        case .filled: return "Filled"
        case .cancelled: return "Cancelled"
        }
    }
}

struct LimitOrderSummary: View {
    @EnvironmentObject private var model: VeltrixModel
    let order: LimitOrder

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            LabeledContent(order.side == .buy ? "Purchase" : "Sale", value: Asset.ticker(order.asset))
            LabeledContent("Quantity", value: model.units(order.units))
            LabeledContent("Limit price", value: model.money(order.limit, privateValue: false, price: true))
            if let filled = order.filledPrice {
                LabeledContent("Fill price", value: model.money(filled, privateValue: false, price: true))
            }
            LabeledContent("Status") { Text(order.status.title) }
            LabeledContent("Date", value: order.date.formatted(date: .abbreviated, time: .standard))
        }.font(.subheadline).panel()
    }
}
