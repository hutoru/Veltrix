import ActivityKit
import SwiftUI
import WidgetKit

private enum WidgetSection: String {
    case portfolio, market, change, earn, wrappedWeek, wrappedMonth
    var title: LocalizedStringKey {
        switch self {
        case .portfolio: return "Portfolio Balance"
        case .market: return "Market Watch"
        case .change: return "Lock Screen Balance"
        case .earn: return "Earn"
        case .wrappedWeek: return "Wrapped · Week"
        case .wrappedMonth: return "Wrapped · Month"
        }
    }
    var families: [WidgetFamily] {
        switch self {
        case .portfolio: return [.systemSmall, .systemMedium, .systemLarge]
        case .market, .earn: return [.systemSmall, .systemMedium]
        case .change: return [.accessoryRectangular]
        case .wrappedWeek, .wrappedMonth: return [.systemMedium, .systemLarge]
        }
    }
    var route: String {
        switch self {
        case .portfolio, .change: return "portfolio"
        case .market: return "markets"
        case .earn: return "earn"
        case .wrappedWeek: return "wrapped/week"
        case .wrappedMonth: return "wrapped/month"
        }
    }

    var isWrapped: Bool { self == .wrappedWeek || self == .wrappedMonth }
}

private struct WidgetEntry: TimelineEntry {
    let date: Date
    let data: WidgetData?
}

private struct Provider: TimelineProvider {
    func placeholder(in context: Context) -> WidgetEntry { .init(date: .now, data: nil) }
    func getSnapshot(in context: Context, completion: @escaping (WidgetEntry) -> Void) {
        completion(.init(date: .now, data: WidgetData.load()))
    }
    func getTimeline(in context: Context, completion: @escaping (Timeline<WidgetEntry>) -> Void) {
        let now = Date()
        completion(Timeline(entries: [.init(date: now, data: WidgetData.load())], policy: .after(now.addingTimeInterval(1_800))))
    }
}

private struct PortfolioWidget: Widget {
    let section: WidgetSection

    init() { section = .portfolio }
    init(section: WidgetSection) { self.section = section }

    var body: some WidgetConfiguration {
        StaticConfiguration(kind: section.rawValue, provider: Provider()) { entry in
            WidgetPanel(section: section, data: entry.data)
                .widgetURL(URL(string: "veltrix://" + section.route))
        }
        .configurationDisplayName(section.title)
        .description("Portfolio data from VELTRIX.")
        .supportedFamilies(section.families)
    }
}

private struct WidgetPanel: View {
    @Environment(\.colorScheme) private var scheme
    @Environment(\.widgetFamily) private var family
    let section: WidgetSection
    let data: WidgetData?

    private var light: Bool { !section.isWrapped && (data?.appearance == "light" || ((data?.appearance == "system" || data == nil) && scheme == .light)) }
    private var accent: Color { section.isWrapped ? Color(red: 0.68, green: 0.98, blue: 0.47) : .blue }

    @ViewBuilder private var background: some View {
        if section.isWrapped {
            LinearGradient(colors: section == .wrappedWeek ? [Color(red: 0.06, green: 0.36, blue: 0.31), .black] :
                           [Color(red: 0.13, green: 0.29, blue: 0.53), .black], startPoint: .topLeading, endPoint: .bottomTrailing)
        } else {
            light ? Color(white: 0.97) : (data?.appearance == "dark" ? .black : Color(red: 15/255, green: 17/255, blue: 27/255))
        }
    }

    var body: some View {
        if family == .accessoryRectangular {
            VStack(alignment: .leading, spacing: 3) {
                Label("Portfolio", systemImage: "wallet.bifold").font(.caption)
                Text(verbatim: data?.balance ?? "—").font(.title2.weight(.medium)).monospacedDigit()
                    .lineLimit(1).minimumScaleFactor(0.5)
            }.frame(maxWidth: .infinity, alignment: .leading)
        } else if #available(iOSApplicationExtension 17.0, *) {
            panel.containerBackground(for: .widget) { background }
        } else {
            panel.padding(12).background(background)
        }
    }

    private var panel: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(section.title).font(.caption.weight(.semibold)).opacity(0.75)
            if let data {
                switch section {
                case .portfolio, .change:
                    Text(verbatim: data.balance).font(.title2.weight(.medium)).monospacedDigit()
                    HStack(spacing: 5) {
                        Text(verbatim: data.change).foregroundStyle(accent)
                        Text("7D").opacity(0.72)
                    }.font(.caption.weight(.medium)).monospacedDigit()
                    if family != .systemSmall && !data.graph.isEmpty { graph(data.graph).frame(minHeight: 20, maxHeight: 75) }
                    if family == .systemLarge { rows(data.assets, count: 5) }
                case .market: rows(data.favorites, count: family == .systemSmall ? 3 : 5)
                case .earn: rows(data.earn, count: family == .systemSmall ? 3 : 5)
                case .wrappedWeek, .wrappedMonth:
                    if let recap = section == .wrappedWeek ? data.week : data.month {
                        wrapped(recap)
                    } else {
                        Text("Open VELTRIX to sync data").font(.footnote)
                    }
                }
                Spacer(minLength: 0)
                Text(data.updated, style: .time).font(.caption2).opacity(0.65)
            } else {
                Spacer(minLength: 0)
                Text("Open VELTRIX to sync data").font(.footnote).opacity(0.8)
                Spacer(minLength: 0)
            }
        }.lineLimit(1).minimumScaleFactor(0.55)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .foregroundStyle(light ? Color.black : Color.white)
    }

    private func wrapped(_ recap: WidgetData.Wrapped) -> some View {
        HStack(spacing: 10) {
            VStack(alignment: .leading, spacing: 3) {
                Text(verbatim: recap.returnRate).font(.system(.largeTitle, design: .monospaced).weight(.bold)).foregroundStyle(accent)
                Text("Total return").font(.caption2)
                if !recap.graph.isEmpty { graph(recap.graph).frame(minHeight: 12, maxHeight: family == .systemLarge ? 100 : 36) }
            }
            Spacer(minLength: 0)
            VStack(alignment: .trailing, spacing: 3) {
                metric("Profit & Loss", recap.profit)
                metric("Portfolio value change", recap.valueChange)
                metric("Best asset by realized P&L", recap.bestAsset ?? "—")
                HStack(spacing: 5) {
                    Text("Trades").opacity(0.72)
                    Text(recap.trades, format: .number).monospacedDigit()
                }.font(.caption2)
            }
        }
    }

    private func metric(_ label: LocalizedStringKey, _ value: String) -> some View {
        VStack(alignment: .trailing, spacing: 1) {
            Text(label).font(.caption2).opacity(0.72)
            Text(verbatim: value).font(.caption.weight(.semibold)).monospacedDigit()
        }
    }

    @ViewBuilder private func rows(_ rows: [WidgetData.Row], count: Int) -> some View {
        if rows.isEmpty { Text("No positions yet").font(.caption).opacity(0.7) }
        ForEach(Array(rows.prefix(count).enumerated()), id: \.offset) { _, row in
            HStack {
                Text(verbatim: row.ticker).font(.caption.weight(.semibold))
                Spacer(minLength: 5)
                Text(verbatim: row.detail).font(.caption).monospacedDigit()
            }
        }
    }

    private func graph(_ segments: [[Double]]) -> some View {
        Canvas { context, size in
            let values = segments.flatMap { $0 }
            guard values.count > 1, let floor = values.min(), let ceiling = values.max() else { return }
            var index = 0
            var outline = Path()
            for segment in segments {
                for (offset, value) in segment.enumerated() {
                    let point = CGPoint(x: size.width * CGFloat(index) / CGFloat(values.count - 1),
                                        y: ceiling == floor ? size.height / 2 : size.height * CGFloat((ceiling - value) / (ceiling - floor)))
                    if offset == 0 { outline.move(to: point) } else { outline.addLine(to: point) }
                    index += 1
                }
            }
            context.stroke(outline, with: .color(accent), style: StrokeStyle(lineWidth: 1.4, lineCap: .round, lineJoin: .round))
        }.accessibilityHidden(true)
    }
}

@available(iOSApplicationExtension 16.1, *)
private struct ActivityWidget: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: OperationAttributes.self) { context in
            VStack(alignment: .leading, spacing: 8) {
                HStack {
                    Image(systemName: context.attributes.symbol).foregroundStyle(tint(context.state.stage))
                    Text(verbatim: context.attributes.title).font(.headline)
                    Spacer()
                    Text(verbatim: "VELTRIX").font(.caption.weight(.semibold)).tracking(1)
                }
                HStack {
                    Text(verbatim: amount(context))
                        .monospacedDigit()
                    Spacer()
                    Text(verbatim: context.state.status).foregroundStyle(tint(context.state.stage))
                }.font(.subheadline)
            }.lineLimit(1).minimumScaleFactor(0.55).padding(14).foregroundStyle(.white)
                .activityBackgroundTint(.black)
                .widgetURL(link(context.attributes.operationID))
        } dynamicIsland: { context in
            DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    Image(systemName: context.attributes.symbol).foregroundStyle(tint(context.state.stage))
                }
                DynamicIslandExpandedRegion(.trailing) {
                    Text(verbatim: "VELTRIX").font(.caption.weight(.semibold))
                }
                DynamicIslandExpandedRegion(.bottom) {
                    VStack(alignment: .leading, spacing: 6) {
                        HStack {
                            Text(verbatim: context.attributes.title).fontWeight(.medium)
                            Spacer()
                            Text(verbatim: amount(context)).monospacedDigit()
                        }
                        Text(verbatim: context.state.status).font(.caption).foregroundStyle(tint(context.state.stage))
                    }.lineLimit(1)
                }
            } compactLeading: {
                Image(systemName: context.attributes.symbol).foregroundStyle(tint(context.state.stage))
            } compactTrailing: {
                Text(verbatim: context.attributes.ticker).font(.caption.weight(.medium))
            } minimal: {
                Image(systemName: context.state.stage == .saved ? "checkmark" : context.attributes.symbol)
                    .foregroundStyle(tint(context.state.stage))
            }.widgetURL(link(context.attributes.operationID))
        }
    }

    private func amount(_ context: ActivityViewContext<OperationAttributes>) -> String {
        context.state.receiptAmount ?? context.attributes.amount ?? context.attributes.quantity ?? context.attributes.ticker
    }

    private func tint(_ stage: OperationAttributes.ContentState.Stage) -> Color {
        switch stage {
        case .saved: return .green
        case .failed: return .red
        case .cancelled: return .gray
        case .processing, .waiting: return Color(red: 0.25, green: 0.5, blue: 1)
        }
    }

    private func link(_ id: UUID) -> URL? { URL(string: "veltrix://activity/" + id.uuidString) }
}

@main struct VeltrixWidgets: WidgetBundle {
    var body: some Widget {
        PortfolioWidget(section: .portfolio)
        PortfolioWidget(section: .market)
        PortfolioWidget(section: .change)
        PortfolioWidget(section: .earn)
        PortfolioWidget(section: .wrappedWeek)
        PortfolioWidget(section: .wrappedMonth)
        if #available(iOSApplicationExtension 16.1, *) {
            ActivityWidget()
        }
    }
}
