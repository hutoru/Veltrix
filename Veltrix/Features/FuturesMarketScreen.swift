import SwiftUI

struct FuturesMarketScreen: View {
    @EnvironmentObject private var model: VeltrixModel
    @State private var pair = PerpetualPair.bitcoin
    @State private var interval = PerpetualInterval.fifteenMinutes
    @State private var contract: FuturesContract?

    var body: some View {
        PageScroll(spacing: 14) {
            Picker("Futures pair", selection: $pair) {
                ForEach(PerpetualPair.allCases) { pair in
                    Text(verbatim: pair.title).tag(pair)
                }
            }
            .pickerStyle(.segmented)
            .accessibilityIdentifier("futures.pair")

            FuturesTickerPanel(pair: pair, market: model.futuresMarket, testing: model.testing, contract: $contract)
                .id(pair)

            NavigationLink { FuturesPositionsScreen() } label: {
                OperationsRow(title: "Futures positions", icon: "list.bullet.rectangle")
            }
            .buttonStyle(.plain)
            .panel(padding: 12)

            FuturesOrderPanel(pair: pair, contract: contract?.pair == pair ? contract : nil)
                .id(pair)

            Picker("Candle interval", selection: $interval) {
                ForEach(PerpetualInterval.allCases) { interval in
                    Text(verbatim: interval.title).tag(interval)
                }
            }
            .pickerStyle(.menu)
            .accessibilityIdentifier("futures.interval")

            FuturesChartPanel(pair: pair, interval: interval, market: model.futuresMarket, testing: model.testing)
                .id(ChartSelection(pair: pair, interval: interval))
        }
        .navigationTitle("USDT-M Futures")
        .navigationBarTitleDisplayMode(.inline)
    }

    private struct ChartSelection: Hashable {
        let pair: PerpetualPair
        let interval: PerpetualInterval
    }
}

private struct FuturesTickerPanel: View {
    @EnvironmentObject private var model: VeltrixModel
    @Environment(\.veltrixTheme) private var theme
    @Environment(\.scenePhase) private var phase
    let pair: PerpetualPair
    let market: FuturesMarketData
    let testing: Bool
    @Binding var contract: FuturesContract?
    @State private var ticker: PerpetualTicker?
    @State private var leverage: Decimal?
    @State private var failed = false

    var body: some View {
        TimelineView(.periodic(from: .now, by: 1)) { context in
            VStack(alignment: .leading, spacing: 10) {
                if let ticker {
                    Text(verbatim: futuresAmount(ticker.last) + " USDT")
                        .font(.title.weight(.semibold).monospacedDigit())
                        .accessibilityLabel(Text("Last price"))
                        .accessibilityValue(Text(verbatim: futuresAmount(ticker.last) + " USDT"))
                    LabeledContent("Change in 24h", value: FinancialFormatter.percent(ticker.changePercent))
                    LabeledContent("Mark price", value: futuresAmount(ticker.mark) + " USDT")
                    LabeledContent("Index price", value: futuresAmount(ticker.index) + " USDT")
                    LabeledContent("Funding rate", value: funding(ticker.fundingRate))
                    LabeledContent("Next funding", value: countdown(to: ticker.nextFunding, from: context.date))
                    LabeledContent("Volume", value: baseAmount(ticker.volume))
                    LabeledContent("Open interest", value: baseAmount(ticker.openInterest))
                    if failed || !ticker.isFresh(at: context.date) {
                        Label("Stale futures quote", systemImage: "clock.badge.exclamationmark")
                            .foregroundStyle(theme.muted)
                    }
                    Text(ticker.updated.formatted(date: .abbreviated, time: .standard))
                        .foregroundStyle(theme.muted)
                } else if failed {
                    Text("Futures quotes unavailable").foregroundStyle(theme.muted)
                } else {
                    ProgressView("Loading quotes")
                }
                LabeledContent("Contract leverage limit", value: leverage.map { futuresAmount($0) + "×" } ?? "—")
                Text(verbatim: "Bybit").foregroundStyle(theme.muted)
            }
            .font(.subheadline.monospacedDigit())
            .panel()
        }
        .task(id: phase) {
            guard phase == .active else { return }
            guard !testing else {
                failed = true
                return
            }
            while !Task.isCancelled {
                do {
                    let observed = try await market.ticker(pair)
                    try Task.checkCancellation()
                    ticker = observed
                    model.acceptFuturesQuotes([observed])
                    failed = false
                } catch {
                    guard !Task.isCancelled else { return }
                    failed = true
                }
                let observedContract = try? await market.contract(pair)
                guard !Task.isCancelled else { return }
                leverage = observedContract?.maximumLeverage
                contract = observedContract
                try? await Task.sleep(nanoseconds: 15_000_000_000)
            }
        }
    }

    private func baseAmount(_ amount: Decimal?) -> String {
        amount.map { futuresAmount($0) + " " + pair.base } ?? "—"
    }

    private func funding(_ rate: Decimal?) -> String {
        guard let rate, let percent = try? MoneyMath.multiply(rate, 100) else { return "—" }
        return futuresAmount(percent) + "%"
    }

    private func countdown(to next: Date?, from now: Date) -> String {
        guard let next, next > now else { return "—" }
        let formatter = DateComponentsFormatter()
        formatter.allowedUnits = [.hour, .minute, .second]
        formatter.unitsStyle = .positional
        formatter.zeroFormattingBehavior = .pad
        return formatter.string(from: next.timeIntervalSince(now)) ?? "—"
    }
}

private struct FuturesChartPanel: View {
    @Environment(\.scenePhase) private var phase
    let pair: PerpetualPair
    let interval: PerpetualInterval
    let market: FuturesMarketData
    let testing: Bool
    @State private var candles = true
    @State private var samples: [ChartSample] = []
    @State private var failed = false

    var body: some View {
        Group {
            if !samples.isEmpty {
                VStack(alignment: .leading, spacing: 6) {
                    VeltrixChart(samples: samples, range: .constant(.day), candles: $candles,
                                 allowsCandles: true, showsRangePicker: false, format: { futuresAmount($0) })
                    if failed { Text("Futures chart update unavailable").font(.caption) }
                }
                .panel()
            } else if failed {
                Text("No chart data").frame(maxWidth: .infinity, alignment: .leading).panel()
            } else {
                ProgressView().frame(maxWidth: .infinity).panel()
            }
        }
        .task(id: phase) {
            guard phase == .active else { return }
            guard !testing else {
                failed = true
                return
            }
            while !Task.isCancelled {
                do {
                    let history = try await market.candles(pair, interval: interval)
                    try Task.checkCancellation()
                    samples = history
                    failed = false
                } catch {
                    guard !Task.isCancelled else { return }
                    failed = true
                }
                try? await Task.sleep(nanoseconds: failed ? 15_000_000_000 : 60_000_000_000)
            }
        }
    }
}

private func futuresAmount(_ amount: Decimal) -> String {
    FinancialFormatter.number(amount, maximum: 8)
}
