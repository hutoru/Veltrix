import SwiftUI

struct TradingAccountsScreen: View {
    @EnvironmentObject private var model: VeltrixModel
    @State private var source = TradingAccount.funding
    @State private var destination = TradingAccount.spot
    @State private var amount = ""
    @State private var fundingDeposit = false
    @FocusState private var editing: Bool

    private var portfolio: Portfolio { model.portfolio }
    private var futures: FuturesAccount { portfolio.futures ?? FuturesAccount() }

    var body: some View {
        PageScroll(spacing: 16) {
            TimelineView(.periodic(from: .now, by: 5)) { context in
                balances(at: context.date)
            }
            VStack(alignment: .leading, spacing: 12) {
                Text(LocalizedStringKey(fundingDeposit ? "Deposit to Funding" : "Internal transfer")).font(.headline)
                if !fundingDeposit {
                    Picker("From account", selection: $source) { accountOptions }
                    Picker("To account", selection: $destination) { accountOptions }
                    TimelineView(.periodic(from: .now, by: 5)) { context in
                        let available = try? portfolio.transferable(from: source, quotes: model.settlementQuotes, at: context.date)
                        LabeledContent("Transferable balance", value: model.money(available))
                    }
                }
                TextField("Amount", text: $amount)
                    .keyboardType(.decimalPad)
                    .textFieldStyle(.roundedBorder)
                    .focused($editing)
                    .accessibilityIdentifier("accounts.amount")
                Button(LocalizedStringKey(fundingDeposit ? "Deposit" : "Transfer"), action: submit)
                    .buttonStyle(PrimaryButtonStyle())
                    .disabled(amount.isEmpty || (!fundingDeposit && source == destination))
                    .accessibilityIdentifier("accounts.submit")
                Button(LocalizedStringKey(fundingDeposit ? "Internal transfer" : "Deposit to Funding")) {
                    editing = false
                    amount = ""
                    fundingDeposit.toggle()
                }
                .buttonStyle(.bordered)
            }
            .panel()
        }
        .navigationTitle("Trading accounts")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItemGroup(placement: .keyboard) {
                Spacer()
                Button("Done") { editing = false }.accessibilityIdentifier("keyboard.done")
            }
        }
    }

    private var accountOptions: some View {
        ForEach(TradingAccount.allCases) { account in
            Text(verbatim: L.text(account.title)).tag(account)
        }
    }

    private func balances(at date: Date) -> some View {
        let pnl = try? FuturesTradingEngine.unrealized(in: futures, quotes: model.settlementQuotes, at: date)
        let cards = try? model.cards.map(\.balance).sorted().reduce(Decimal.zero, MoneyMath.addValuation)
        let total: Decimal? = {
            guard let pnl, let cards, let booked = try? portfolio.value(prices: model.prices) else { return nil }
            return try? MoneyMath.addValuation(MoneyMath.addValuation(booked, cards), pnl)
        }()
        return VStack(alignment: .leading, spacing: 10) {
            LabeledContent("Total account equity", value: model.money(total))
                .font(.headline)
            LabeledContent("Funding account", value: model.money(portfolio.balance(in: .funding)))
            LabeledContent("Spot account", value: model.money(try? portfolio.spotValue(prices: model.prices)))
            LabeledContent("Spot available cash", value: model.money(try? portfolio.freeCash()))
            LabeledContent("Futures account", value: model.money(portfolio.balance(in: .futures)))
            LabeledContent("Used margin", value: model.money(try? futures.usedMargin()))
            LabeledContent("Available margin", value: model.money(try? FuturesTradingEngine.available(
                in: futures, quotes: model.settlementQuotes, at: date)))
            LabeledContent("Unrealized P&L", value: model.money(pnl))
            LabeledContent("Cards", value: model.money(cards))
        }
        .font(.subheadline.monospacedDigit())
        .panel()
    }

    private func submit() {
        guard let value = Display.amount(amount), value > 0 else {
            model.error = Display.error(SimulationError.invalidAmount)
            return
        }
        let command = fundingDeposit ? Command.depositFunding(value) : .moveAccountFunds(value, from: source, to: destination)
        if model.execute(command) {
            amount = ""
            editing = false
        }
    }
}
