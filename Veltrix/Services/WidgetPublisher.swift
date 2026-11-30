import Foundation
import OSLog
import WidgetKit

@MainActor enum WidgetPublisher {
    private static var last: WidgetData?
    private static let logger = Logger(subsystem: "app.veltrix.simulation", category: "WidgetPublisher")

    static var installationIssue: LocalizedWidgetIssue? {
        if !WidgetData.extensionInstalled { return .extensionMissing }
        if WidgetData.location == nil { return .groupUnavailable }
        return nil
    }

    enum LocalizedWidgetIssue: String {
        case extensionMissing = "The VELTRIX extension is missing from this installation."
        case groupUnavailable = "The widget data container is unavailable. Check App Groups in the installation signature."
    }

    static func publish(_ model: VeltrixModel, force: Bool = false) {
        guard !model.testing, let file = WidgetData.location else { return }
        guard !model.onSet, !model.storageError else {
            do {
                guard FileManager.default.fileExists(atPath: file.path) else { return }
                try FileManager.default.removeItem(at: file)
                last = nil
                WidgetCenter.shared.reloadAllTimelines()
            } catch {
                logger.error("Unable to remove widget snapshot: \((error as NSError).code, privacy: .public)")
            }
            return
        }
        let now = Date()
        if !force, let last, now.timeIntervalSince(last.updated) < 900 { return }
        let hide = model.hide || model.widgetPrivacy
        let portfolio = model.portfolio
        let prices = model.prices
        let observed = try? portfolio.value(prices: prices)
        let liveValue = try? portfolio.value(prices: model.usablePrices)
        let week = wrapped(.week, portfolio: portfolio, liveValue: liveValue, now: now, hide: hide, model: model)
        let month = wrapped(.month, portfolio: portfolio, liveValue: liveValue, now: now, hide: hide, model: model)
        let ranked = Asset.catalog.compactMap { asset -> (asset: Asset, value: Decimal)? in
            guard let position = portfolio.positions[asset.id], let quote = prices[asset.id],
                  let value = try? MoneyMath.multiply(position.units, quote) else { return nil }
            return (asset, value)
        }.sorted { $0.value == $1.value ? $0.asset.id < $1.asset.id : $0.value > $1.value }
        let favorites = Asset.catalog.filter { model.favorites.contains($0.id) }.prefix(6)
        let stakes = portfolio.stakes ?? []
        let stakeRows = Dictionary(grouping: stakes, by: \.asset).sorted { $0.key < $1.key }.compactMap { asset, positions -> WidgetData.Row? in
            guard let units = try? positions.map(\.units).reduce(Decimal.zero, MoneyMath.addValuation) else {
                return nil
            }
            return .init(ticker: Asset.ticker(asset), detail: hide ? "••••" : model.units(units))
        }
        let data = WidgetData(appearance: model.theme.rawValue, balance: hide ? "••••••" : model.money(observed),
                              change: week.returnRate,
                              assets: ranked.prefix(5).map { .init(ticker: $0.asset.ticker, detail: hide ? "••••" : model.money($0.value)) },
                              favorites: favorites.map { .init(ticker: $0.ticker, detail: hide ? "••••" : model.money(prices[$0.id], price: true)) },
                              earn: Array(stakeRows.prefix(5)), graph: week.graph, updated: now, week: week, month: month)
        do {
            let bytes = try JSONEncoder().encode(data)
            try bytes.write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            last = data
            WidgetCenter.shared.reloadAllTimelines()
        } catch {
            logger.error("Unable to write widget snapshot: \((error as NSError).code, privacy: .public)")
        }
    }

    private static func wrapped(_ range: ChartRange, portfolio: Portfolio, liveValue: Decimal?, now: Date,
                                hide: Bool, model: VeltrixModel) -> WidgetData.Wrapped {
        let recap = portfolio.recap(since: range.start(from: now) ?? .distantPast, until: now, liveValue: liveValue)
        let samples = hide ? [] : portfolio.chart(range: range, performance: true, liveValue: liveValue, now: now)
        let stride = max(1, (samples.count - 1 + 94) / 95)
        var segments = [[Double]]()
        var lastSeries: Int?
        for (index, sample) in samples.enumerated() {
            guard index.isMultiple(of: stride) || index == samples.count - 1 else { continue }
            if segments.isEmpty || lastSeries != sample.series { segments.append([]) }
            segments[segments.count - 1].append(NSDecimalNumber(decimal: sample.close).doubleValue)
            lastSeries = sample.series
        }
        return .init(returnRate: hide ? "••••" : Display.percent(recap.returnRate),
                     profit: hide ? "••••" : model.signedMoney(recap.profit),
                     valueChange: hide ? "••••" : model.signedMoney(recap.valueChange),
                     bestAsset: recap.bestAsset.map(Asset.ticker), trades: recap.trades, graph: segments)
    }
}
