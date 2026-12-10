import Charts
import SwiftUI

struct ComparisonSeries: Identifiable {
    let asset: Asset
    let samples: [ChartSample]
    let volatility: Double?
    let source: String
    var id: String { asset.id }

    static func color(_ index: Int) -> Color {
        [.blue, .teal, .orange][index % 3]
    }
}

struct VeltrixChart: View {
    @Environment(\.veltrixTheme) private var theme
    let samples: [ChartSample]
    @Binding var range: ChartRange
    @Binding var candles: Bool
    let allowsCandles: Bool
    var height: CGFloat = 190
    var compact = false
    var mini = false
    var compareAmounts = false
    var showsRangePicker = true
    var ranges = ChartRange.allCases
    var rangeLabel: (ChartRange) -> String = { $0.displayTitle }
    var comparison: [ComparisonSeries]? = nil
    var format: (Decimal) -> String
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.scenePhase) private var phase
    @State private var selected: Date?
    @State private var baseline: Date?
    @State private var zoom: CGFloat = 1
    @GestureState private var pinch: CGFloat = 1
    @State private var replay: Task<Void, Never>?
    @State private var replayCount: Int?

    private var focus: ChartSample? { selected.flatMap { date in samples.first { $0.date == date } } }
    private var anchor: ChartSample? { baseline.flatMap { date in samples.first { $0.date == date } } }
    private var visible: [ChartSample] {
        let factor = max(1, min(20, zoom * pinch))
        let count = min(samples.count, max(6, Int(Double(samples.count) / Double(factor))))
        return Array(samples.suffix(count))
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 13) {
            if let comparison {
                if comparison.isEmpty {
                    EmptyPanel(icon: "waveform.path", title: "No chart data", detail: "History appears when values become available.")
                } else {
                    comparisonPlot(comparison)
                }
            } else if mini {
                if let focus {
                    HStack(spacing: 6) {
                        Text(focus.date.formatted(date: .abbreviated, time: .shortened))
                            .foregroundStyle(theme.muted)
                        Spacer(minLength: 0)
                        Text(verbatim: format(focus.close))
                    }.lineLimit(1).minimumScaleFactor(0.65)
                }
                if samples.isEmpty {
                    Text("No chart data").foregroundStyle(theme.muted)
                } else {
                    plotting.frame(height: height)
                        .accessibilityLabel(Text("Historical chart"))
                        .accessibilityValue(accessibilityValue)
                }
            } else if compact {
                if !samples.isEmpty {
                    plotting.frame(height: height).allowsHitTesting(false)
                        .accessibilityLabel(Text("Portfolio performance"))
                }
            } else if samples.isEmpty || (compareAmounts && samples.count < 2) {
                EmptyPanel(icon: "waveform.path", title: "No chart data", detail: "History appears when values become available.")
            } else {
                readout
                plotting
                    .frame(height: samples.count < 3 ? min(130, height) : height)
                    .accessibilityLabel(Text("Historical chart"))
                    .accessibilityValue(accessibilityValue)
                    .accessibilityAdjustableAction { direction in
                        guard !visible.isEmpty else { return }
                        let index = visible.firstIndex { $0.date == selected } ?? visible.count - 1
                        switch direction {
                        case .increment: selected = visible[min(visible.count - 1, index + 1)].date
                        case .decrement: selected = visible[max(0, index - 1)].date
                        @unknown default: break
                        }
                    }
            }

            if !compact && !mini { controls }
        }
        .onChange(of: range) { _ in clearInteraction() }
        .onChange(of: candles) { _ in clearInteraction() }
        .onChange(of: phase) { state in if state != .active { stopReplay() } }
        .onDisappear { stopReplay() }
    }

    private func comparisonPlot(_ series: [ComparisonSeries]) -> some View {
        let selection = selected.map { date in
            series.map { line in
                line.samples.min { abs($0.date.timeIntervalSince(date)) < abs($1.date.timeIntervalSince(date)) }
            }
        }
        return VStack(alignment: .leading, spacing: 8) {
            if let selected {
                Text(selected.formatted(date: .abbreviated, time: .shortened))
                    .font(.caption).foregroundStyle(theme.muted)
            }
            HStack(spacing: 10) {
                ForEach(Array(series.enumerated()), id: \.element.id) { index, line in
                    let sample = selection?[index] ?? line.samples.last
                    Text(verbatim: line.asset.ticker + " " + (sample.map { format($0.close) } ?? "—"))
                        .font(.caption.weight(.semibold).monospacedDigit())
                        .foregroundStyle(ComparisonSeries.color(index))
                        .lineLimit(1).minimumScaleFactor(0.5)
                }
            }
            Chart {
                ForEach(Array(series.enumerated()), id: \.element.id) { index, line in
                    ForEach(line.samples) { sample in
                        LineMark(x: .value("Date", sample.date), y: .value("Return", double(sample.close)),
                                 series: .value("Asset", line.id))
                            .foregroundStyle(ComparisonSeries.color(index))
                            .lineStyle(StrokeStyle(lineWidth: 1.8, lineCap: .round, lineJoin: .round))
                    }
                    if let selection, let sample = selection[index] {
                        PointMark(x: .value("Date", sample.date), y: .value("Return", double(sample.close)))
                            .foregroundStyle(ComparisonSeries.color(index)).symbolSize(35)
                    }
                }
                if let selected {
                    RuleMark(x: .value("Date", selected)).foregroundStyle(theme.muted)
                        .lineStyle(StrokeStyle(lineWidth: 0.9, dash: [3, 3]))
                }
            }
            .chartXAxis { AxisMarks(values: .automatic(desiredCount: 3)) }
            .chartYAxis {
                AxisMarks(values: .automatic(desiredCount: 4)) { value in
                    AxisGridLine(stroke: StrokeStyle(lineWidth: 0.5, dash: [3, 4]))
                    if let amount = value.as(Double.self), amount.isFinite {
                        AxisValueLabel { Text(verbatim: format(Decimal(amount))).font(.caption2) }
                    }
                }
            }
            .chartOverlay { proxy in
                GeometryReader { geometry in
                    let plot = geometry[proxy.plotAreaFrame]
                    Rectangle().fill(.clear).contentShape(Rectangle())
                        .gesture(DragGesture(minimumDistance: 0).onChanged { event in
                            let x = min(max(event.location.x - plot.minX, 0), plot.width)
                            if let date: Date = proxy.value(atX: x) { selected = date }
                        })
                        .accessibilityHidden(true)
                }
            }
            .frame(height: height)
            .accessibilityLabel(Text("Asset comparison chart"))
        }
    }

    private var controls: some View {
        VStack(alignment: .leading, spacing: 13) {
            if showsRangePicker {
                HStack(spacing: 2) {
                    ForEach(ranges, id: \.self) { value in
                        Button {
                            range = value
                            Feedback.tap()
                        } label: {
                            Text(verbatim: rangeLabel(value)).font(.system(size: 11, weight: .semibold, design: .monospaced))
                                .frame(maxWidth: .infinity, minHeight: 40)
                                .foregroundStyle(range == value ? theme.highlight : theme.muted)
                                .background(range == value ? theme.accent.opacity(0.15) : .clear,
                                            in: RoundedRectangle(cornerRadius: 9))
                        }
                        .buttonStyle(.plain)
                        .accessibilityAddTraits(range == value ? .isSelected : [])
                    }
                }
                .padding(.vertical, 4)
                .overlay(alignment: .top) { Rectangle().fill(theme.separator).frame(height: 1) }
            }

            HStack(spacing: 12) {
                if allowsCandles {
                    Button {
                        candles.toggle()
                        Feedback.tap()
                    } label: {
                        Image(systemName: candles ? "chart.line.uptrend.xyaxis" : "chart.bar.xaxis")
                    }
                    .accessibilityLabel(Text(candles ? "Line chart" : "Candlestick chart"))
                }
                if !samples.isEmpty {
                    Button { replay == nil ? startReplay() : stopReplay() } label: {
                        Label(replay == nil ? "Replay" : "Stop", systemImage: replay == nil ? "play.fill" : "stop.fill")
                    }
                    .disabled(samples.count < 2)
                    Button {
                        if baseline != nil { baseline = nil }
                        else { baseline = (focus ?? visible.first)?.date }
                        Feedback.tap()
                    } label: {
                        Label(baseline == nil ? "Compare" : "Clear", systemImage: "scope")
                    }
                    if zoom > 1 {
                        Button { zoom = 1 } label: { Image(systemName: "arrow.uturn.backward") }
                            .accessibilityLabel(Text("Reset zoom"))
                    }
                }
            }
            .font(.caption.weight(.semibold))
            .buttonStyle(.bordered)
            .tint(theme.highlight)
        }
    }

    private var accessibilityValue: Text {
        if let item = focus ?? visible.last {
            return Text(verbatim: format(item.close)) + Text(" · ") + Text(item.date, style: .date)
        }
        return Text("No chart data")
    }

    private var readout: some View {
        HStack {
            if let value = focus ?? visible.last {
                VStack(alignment: .leading, spacing: 3) {
                    CountValue(text: format(value.close)).font(.title3.weight(.semibold))
                    Text(value.date.formatted(date: .abbreviated, time: .shortened)).font(.caption2).foregroundStyle(theme.muted)
                }
            }
            Spacer()
            if let a = anchor, let b = focus, let difference = try? MoneyMath.subtractValuation(b.close, a.close) {
                if compareAmounts {
                    comparison(format(difference), value: difference)
                } else if a.close != 0,
                          let percent = try? MoneyMath.multiply(MoneyMath.divide(difference, a.close), 100) {
                    comparison(Display.percent(percent), value: percent)
                }
            }
        }
        .frame(minHeight: 38, alignment: .leading)
    }

    private func comparison(_ text: String, value: Decimal) -> some View {
        Text(verbatim: text).font(.subheadline.weight(.semibold).monospacedDigit())
            .foregroundStyle(value >= 0 ? theme.positive : theme.negative)
    }

    private var plotting: some View {
        let plotted = visible
        let data = Array(plotted.prefix(replayCount ?? plotted.count))
        let visibleChange = (plotted.last?.close ?? 0) - (plotted.first?.close ?? 0)
        let periodChange = (samples.last?.close ?? 0) - (samples.first?.close ?? 0)
        let change = MoneyMath.round(mini || compareAmounts ? periodChange : visibleChange, scale: 8)
        let trend = change == 0 ? theme.highlight : (change > 0 ? theme.positive : theme.negative)
        let hasGaps = plotted.first?.series != plotted.last?.series
        let seriesSizes = Dictionary(grouping: plotted) { $0.series ?? 0 }.mapValues(\.count)
        let prices = plotted.flatMap { sample -> [Double] in
            [double(sample.low ?? sample.close), double(sample.high ?? sample.close)]
        }
        let minimum = prices.min() ?? 0
        let maximum = prices.max() ?? 0
        let padding = max((maximum - minimum) * 0.12, max(abs(maximum) * 0.0001, 1e-12))
        let first = plotted.first?.date ?? .distantPast
        let last = max(plotted.last?.date ?? first, first.addingTimeInterval(1))
        return Chart {
            ForEach(data) { sample in
                if candles, let open = sample.open, let high = sample.high, let low = sample.low {
                    let shade = sample.close >= open ? theme.positive : theme.negative
                    RuleMark(x: .value("Date", sample.date), yStart: .value("Low", double(low)), yEnd: .value("High", double(high)))
                        .foregroundStyle(shade)
                    RectangleMark(x: .value("Date", sample.date), yStart: .value("Open", double(open)),
                                  yEnd: .value("Close", double(sample.close)), width: .fixed(data.count > 100 ? 2 : 5))
                        .foregroundStyle(shade)
                    if open == sample.close {
                        PointMark(x: .value("Date", sample.date), y: .value("Price", double(open)))
                            .foregroundStyle(shade).symbolSize(8)
                    }
                } else {
                    if plotted.count >= 2 && !hasGaps { AreaMark(x: .value("Date", sample.date), yStart: .value("Floor", minimum - padding),
                             yEnd: .value("Price", double(sample.close)))
                        .interpolationMethod(mini ? .monotone : .linear)
                        .foregroundStyle(LinearGradient(colors: [trend.opacity(0.19), trend.opacity(0.01)],
                                                        startPoint: .top, endPoint: .bottom)) }
                    if plotted.count >= 2 {
                        LineMark(x: .value("Date", sample.date), y: .value("Price", double(sample.close)),
                                 series: .value("Series", sample.series ?? 0))
                            .foregroundStyle(trend)
                            .interpolationMethod(mini ? .monotone : .linear)
                            .lineStyle(StrokeStyle(lineWidth: 1.8, lineCap: .round, lineJoin: .round))
                    }
                    if data.count == 1 || seriesSizes[sample.series ?? 0] == 1 ||
                        (compareAmounts && sample.date == plotted.last?.date) {
                        PointMark(x: .value("Date", sample.date), y: .value("Price", double(sample.close)))
                            .foregroundStyle(trend).symbolSize(30)
                    }
                }
            }
            if !mini, let latest = plotted.last, plotted.count > 2, replay == nil {
                RuleMark(y: .value("Latest price", double(latest.close)))
                    .foregroundStyle(trend.opacity(0.36)).lineStyle(StrokeStyle(lineWidth: 0.8, dash: [3, 4]))
            }
            if let anchor, anchor.date >= first, anchor.date <= last {
                RuleMark(x: .value("Date", anchor.date))
                    .foregroundStyle(theme.muted).lineStyle(StrokeStyle(dash: [3, 3]))
            }
            if let focus, focus.date >= first, focus.date <= last {
                RuleMark(x: .value("Date", focus.date))
                    .foregroundStyle(theme.highlight).lineStyle(StrokeStyle(lineWidth: 0.9))
                RuleMark(y: .value("Selected price", double(focus.close)))
                    .foregroundStyle(theme.muted.opacity(0.5)).lineStyle(StrokeStyle(lineWidth: 0.7, dash: [3, 3]))
                PointMark(x: .value("Date", focus.date), y: .value("Price", double(focus.close)))
                    .foregroundStyle(theme.highlight).symbolSize(48)
            }
        }
        .chartYScale(domain: (minimum - padding)...(maximum + padding))
        .chartXScale(domain: first...last, range: .plotDimension(padding: compareAmounts ? 12 : 0))
        .chartXAxis {
            if !mini && !compact && (!compareAmounts || last.timeIntervalSince(first) >= 60) {
                AxisMarks(values: .automatic(desiredCount: 3)) { _ in
                    AxisValueLabel().foregroundStyle(theme.muted)
                }
            }
        }
        .chartYAxis {
            if !mini && !compact && compareAmounts && minimum == maximum {
                AxisMarks(position: .trailing, values: [minimum]) { _ in
                    AxisValueLabel { Text(verbatim: format(Decimal(minimum))).font(.caption2) }
                }
            } else if !mini && !compact {
                AxisMarks(position: .trailing, values: .automatic(desiredCount: 3)) { value in
                    AxisGridLine(stroke: StrokeStyle(lineWidth: 0.5, dash: [3, 4]))
                        .foregroundStyle(theme.muted.opacity(0.36))
                    if let amount = value.as(Double.self), amount.isFinite {
                        AxisValueLabel { Text(verbatim: format(Decimal(amount))).font(.caption2) }
                    }
                }
            }
        }
        .chartOverlay { proxy in
            GeometryReader { geometry in
                let plot = geometry[proxy.plotAreaFrame]
                Rectangle().fill(.clear).contentShape(Rectangle())
                    .gesture(DragGesture(minimumDistance: 0).onChanged { event in
                        guard !plotted.isEmpty, replay == nil,
                              let date: Date = proxy.value(atX: min(max(event.location.x - plot.minX, 0), plot.width)),
                              let sample = plotted.min(by: { abs($0.date.timeIntervalSince(date)) < abs($1.date.timeIntervalSince(date)) }),
                              sample.date != selected else { return }
                        selected = sample.date
                        Feedback.tap()
                    })
                    .simultaneousGesture(MagnificationGesture()
                        .updating($pinch) { value, state, _ in state = value }
                        .onEnded { zoom = min(20, max(1, zoom * $0)) })
                    .accessibilityHidden(true)
                if replay == nil, selected == nil, let latest = plotted.last,
                   let x = proxy.position(forX: latest.date), let y = proxy.position(forY: double(latest.close)) {
                    Circle()
                        .fill(trend)
                        .frame(width: 6, height: 6)
                        .position(x: plot.minX + x, y: plot.minY + y)
                        .allowsHitTesting(false)
                        .accessibilityHidden(true)
                }
            }
        }
        .animation(reduceMotion ? nil : .easeOut(duration: 0.25), value: samples.count)
    }

    private func double(_ amount: Decimal) -> Double { NSDecimalNumber(decimal: amount).doubleValue }

    private func clearInteraction() {
        stopReplay()
        selected = nil
        baseline = nil
        zoom = 1
    }

    private func startReplay() {
        let count = visible.count
        guard count > 1 else { return }
        selected = nil
        replayCount = 1
        replay = Task { @MainActor in
            let steps = reduceMotion ? 12 : 48
            for step in 1...steps {
                try? await Task.sleep(nanoseconds: reduceMotion ? 180_000_000 : 45_000_000)
                guard !Task.isCancelled else { return }
                replayCount = max(1, step * count / steps)
            }
            replayCount = nil
            replay = nil
        }
    }

    private func stopReplay() {
        replay?.cancel()
        replay = nil
        replayCount = nil
    }
}
