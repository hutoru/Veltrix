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
        if !force, let last, now.timeIntervalSince(last.updated) < 60 { return }
        let hide = model.hide || model.widgetPrivacy
        let portfolio = model.portfolio
        let prices = model.prices
        let observed = try? portfolio.value(prices: prices)
        let performance = portfolio.performance(since: now.addingTimeInterval(-7 * 86_400), until: now,
                                                liveValue: observed, includesPoints: false)
        let ranked = Asset.catalog.compactMap { asset -> (asset: Asset, value: Decimal)? in
            guard let position = portfolio.positions[asset.id], let quote = prices[asset.id],
                  let value = try? MoneyMath.multiply(position.units, quote) else { return nil }
            return (asset, value)
        }.sorted { $0.value == $1.value ? $0.asset.id < $1.asset.id : $0.value > $1.value }
        let favorites = Asset.catalog.filter { model.favorites.contains($0.id) }.prefix(6)
        let stakes = portfolio.stakes ?? []
        let samples = hide ? [] : portfolio.chart(range: .week, performance: true, liveValue: observed, now: now)
        let stride = max(1, (samples.count - 1 + 94) / 95)
        var segments = [[Double]]()
        var lastSeries: Int?
        for (index, sample) in samples.enumerated() {
            guard index.isMultiple(of: stride) || index == samples.count - 1 else { continue }
            if segments.isEmpty || lastSeries != sample.series { segments.append([]) }
            segments[segments.count - 1].append(NSDecimalNumber(decimal: sample.close).doubleValue)
            lastSeries = sample.series
        }
        let data = WidgetData(appearance: model.theme.rawValue, balance: hide ? "••••••" : model.money(observed),
                              change: hide ? "••••" : Display.percent(performance.change?.percent),
                              assets: ranked.prefix(5).map { .init(ticker: $0.asset.ticker, detail: hide ? "••••" : model.money($0.value)) },
                              favorites: favorites.map { .init(ticker: $0.ticker, detail: hide ? "••••" : model.money(prices[$0.id], price: true)) },
                              earn: stakes.prefix(5).map { .init(ticker: Asset.ticker($0.asset), detail: hide ? "••••" : model.units($0.units)) },
                              graph: segments, updated: now)
        do {
            let bytes = try JSONEncoder().encode(data)
            try bytes.write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            last = data
            WidgetCenter.shared.reloadAllTimelines()
        } catch {
            logger.error("Unable to write widget snapshot: \((error as NSError).code, privacy: .public)")
        }
    }
}
