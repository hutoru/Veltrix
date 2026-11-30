import SwiftUI

struct TokenCompareScreen: View {
    @Environment(\.veltrixTheme) private var theme
    @EnvironmentObject private var model: VeltrixModel
    @State private var assets = Array(Asset.cryptoCatalog.prefix(2))
    @State private var range = ChartRange.week
    @State private var result: ResultSet?
    @State private var retry = 0

    private struct Request: Equatable {
        let assets: [Asset]
        let range: ChartRange
        let retry: Int
    }

    private struct ResultSet {
        let request: Request
        let series: [ComparisonSeries]
        let cached: Set<String>
    }

    var body: some View {
        let request = Request(assets: assets, range: range, retry: retry)
        let visible = result.flatMap { $0.request == request ? $0 : nil }
        PageScroll {
            HStack(spacing: 6) {
                ForEach(assets) { asset in
                    Button {
                        assets.removeAll { $0 == asset }
                        Feedback.tap()
                    } label: {
                        Label(asset.ticker, systemImage: "xmark").font(.caption.weight(.semibold))
                            .lineLimit(1).minimumScaleFactor(0.7).padding(.horizontal, 9).frame(minHeight: 44)
                            .background(theme.surface, in: Capsule())
                    }.buttonStyle(.plain)
                        .accessibilityLabel(Text("Remove asset") + Text(verbatim: " " + asset.ticker))
                }
                if assets.count < 3 {
                    Menu {
                        ForEach(Asset.catalog.filter { !assets.contains($0) && (!$0.isTokenizedStock || model.quotes[$0.id]?.price != nil) }) { asset in
                            Button(asset.ticker + " · " + asset.name) { assets.append(asset); Feedback.tap() }
                        }
                    } label: {
                        Image(systemName: "plus").frame(width: 44, height: 44)
                            .background(theme.surface, in: Circle())
                    }.accessibilityLabel(Text("Add comparison asset"))
                }
            }
            if !assets.isEmpty {
                if visible == nil {
                    ProgressView().frame(maxWidth: .infinity)
                }
                VeltrixChart(samples: [], range: $range, candles: .constant(false), allowsCandles: false,
                             ranges: [.day, .week, .month, .quarter, .year],
                             rangeLabel: { [.day, .week].contains($0) ? $0.rawValue : $0.displayTitle },
                             comparison: visible?.series ?? []) { Display.percent($0) }
                    .id(assets)
                if let visible {
                    ForEach(assets) { asset in
                        assetMetrics(asset, series: visible.series.first { $0.asset == asset }, cached: visible.cached.contains(asset.id))
                    }
                    if visible.series.count != assets.count || !visible.cached.isEmpty {
                        Button("Retry") { retry += 1 }.buttonStyle(.bordered)
                    }
                }
            }
        }
        .navigationTitle("Token Compare").navigationBarTitleDisplayMode(.inline)
        .task(id: request) { await load(request) }
    }

    private func assetMetrics(_ asset: Asset, series: ComparisonSeries?, cached: Bool) -> some View {
        let quote = model.quotes[asset.id]
        return VStack(alignment: .leading, spacing: 8) {
            HStack {
                CoinIcon(asset: asset, url: quote?.image, size: 27)
                Text(verbatim: asset.name).font(.headline)
                Spacer(minLength: 4)
                Text(verbatim: Display.percent(series?.samples.last?.close)).monospacedDigit()
            }
            LabeledContent("Market cap", value: model.compactMarketValue(quote?.marketCap))
            LabeledContent("Trading volume · 24H", value: model.compactMarketValue(quote?.volume))
            LabeledContent("Volatility", value: Display.percent(series?.volatility.map { Decimal($0) }))
            if let series {
                HStack(spacing: 5) {
                    Text(verbatim: series.source)
                    if cached { Text("· Saved market data") }
                }.font(.caption2).foregroundStyle(theme.muted)
            } else {
                Text("No comparable price history").font(.caption).foregroundStyle(theme.muted)
            }
        }.font(.subheadline).panel(padding: 12)
    }

    private func load(_ request: Request) async {
        let model = model
        let responses = await withTaskGroup(of: (String, MarketHistory?, Bool).self) { tasks in
            for asset in request.assets {
                tasks.addTask {
                    do {
                        return (asset.id, try await model.loadHistory(asset, range: request.range, candles: false), false)
                    } catch {
                        guard !Task.isCancelled else { return (asset.id, nil, false) }
                        let cached = await model.cachedHistory(asset, range: request.range, candles: false)
                        return (asset.id, cached?.value, cached != nil)
                    }
                }
            }
            var values: [(String, MarketHistory?, Bool)] = []
            for await value in tasks { values.append(value) }
            return values
        }
        guard !Task.isCancelled else { return }
        let histories = Dictionary(uniqueKeysWithValues: responses.compactMap { id, history, _ in history.map { (id, $0) } })
        let series = ComparisonSeries.make(assets: request.assets, histories: histories, range: request.range)
        result = ResultSet(request: request, series: series, cached: Set(responses.filter { $0.2 }.map { $0.0 }))
    }
}

extension ComparisonSeries {
    static func make(assets: [Asset], histories: [String: MarketHistory], range: ChartRange) -> [Self] {
        let available = assets.compactMap { asset -> (Asset, MarketHistory, [ChartSample])? in
            guard let history = histories[asset.id] else { return nil }
            let points = history.samples.filter { $0.close > 0 }.sorted { $0.date < $1.date }
            return points.count >= 2 ? (asset, history, points) : nil
        }
        guard let start = available.compactMap({ $0.2.first?.date }).max(),
              let end = available.compactMap({ $0.2.last?.date }).min(), start < end else { return [] }
        let interval: TimeInterval = range == .day ? 3_600 : (range == .week ? 21_600 : 86_400)
        return available.compactMap { asset, history, points in
            let window = points.filter { $0.date >= start && $0.date <= end }
            guard window.count >= 2, let initial = window.first?.close else { return nil }
            let normalized = window.compactMap { point -> ChartSample? in
                guard let change = try? MoneyMath.multiply(MoneyMath.divide(point.close - initial, initial), 100) else { return nil }
                return ChartSample(date: point.date, close: change)
            }
            guard normalized.count >= 2 else { return nil }
            return .init(asset: asset, samples: normalized, volatility: volatility(window, interval: interval), source: history.source)
        }
    }

    private static func volatility(_ points: [ChartSample], interval: TimeInterval) -> Double? {
        var buckets: [Int: Double] = [:]
        for point in points {
            let price = NSDecimalNumber(decimal: point.close).doubleValue
            if price.isFinite && price > 0 { buckets[Int(floor(point.date.timeIntervalSince1970 / interval))] = price }
        }
        let returns = buckets.keys.sorted().compactMap { index -> Double? in
            guard let price = buckets[index], let previous = buckets[index - 1] else { return nil }
            return log(price / previous)
        }.filter(\.isFinite)
        guard returns.count > 1 else { return nil }
        let average = returns.reduce(0, +) / Double(returns.count)
        let squaredError = returns.reduce(0) { $0 + ($1 - average) * ($1 - average) }
        return (squaredError / Double(returns.count - 1)).squareRoot() * 100
    }
}
