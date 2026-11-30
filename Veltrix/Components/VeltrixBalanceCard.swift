import SwiftUI

struct PortfolioBalanceHeader: View {
    @Environment(\.veltrixTheme) private var theme
    @EnvironmentObject private var model: VeltrixModel
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @GestureState(resetTransaction: Transaction(animation: .spring(response: 0.32, dampingFraction: 0.85)))
    private var slide: CGFloat = 0
    @ScaledMetric(relativeTo: .largeTitle) private var balanceSize: CGFloat = 46

    let portfolio: Portfolio
    let value: Decimal?

    private var portfolios: [Portfolio] { model.ledger.portfolios }
    private var activeIndex: Int { portfolios.firstIndex { $0.id == portfolio.id } ?? 0 }

    var body: some View {
        let now = Date()
        let change = portfolio.performance(since: .distantPast, until: now,
                                           liveValue: try? portfolio.value(prices: model.usablePrices),
                                           includesPoints: false).change
        VStack(alignment: .leading, spacing: 2) {
            HStack {
                Menu {
                    ForEach(portfolios) { item in
                        Button { select(item) } label: {
                            if item.id == portfolio.id { Label(item.name, systemImage: "checkmark") }
                            else { Text(verbatim: item.name) }
                        }
                    }
                } label: {
                    HStack(spacing: 6) {
                        Text(verbatim: portfolio.name).font(.subheadline)
                            .lineLimit(1)
                        Image(systemName: "chevron.down").font(.caption.weight(.semibold))
                    }
                    .foregroundStyle(theme.muted)
                    .frame(minHeight: 44)
                }
                .accessibilityLabel(Text("Portfolios"))
                .accessibilityValue(Text(verbatim: portfolio.name))
                Spacer(minLength: 4)
                Button {
                    withAnimation(reduceMotion || UITestMode.enabled ? nil : .easeOut(duration: 0.2)) {
                        model.hide.toggle()
                    }
                    Feedback.tap()
                } label: {
                    Image(systemName: model.hide ? "eye.slash" : "eye")
                        .font(.subheadline)
                        .foregroundStyle(theme.muted)
                        .frame(width: 44, height: 44)
                }
                .buttonStyle(.plain)
                .accessibilityLabel(Text(model.hide ? "Show balances" : "Hide balances"))
            }

            VStack(alignment: .leading, spacing: 2) {
                CountValue(text: model.money(value, fixedDigits: 2))
                    .font(.system(size: balanceSize, weight: .medium))
                    .tracking(-1.2)
                    .lineLimit(1)
                    .minimumScaleFactor(0.3)
                    .accessibilityIdentifier("portfolio.total")

                if !model.hide {
                    if let change {
                        let tint: Color = change.value < 0 ? theme.negative : (change.value > 0 ? theme.positive : theme.muted)
                        HStack(spacing: 6) {
                            CountValue(text: model.signedMoney(change.value, fixedDigits: 2))
                                .foregroundStyle(tint)
                            if let percent = change.percent {
                                CountValue(text: Display.percent(percent))
                                    .font(.caption.weight(.semibold))
                                    .foregroundStyle(tint)
                                    .padding(.horizontal, 7).padding(.vertical, 3)
                                    .background(tint.opacity(0.13), in: Capsule())
                            }
                        }
                        .font(.subheadline.weight(.medium).monospacedDigit())
                        .lineLimit(1).minimumScaleFactor(0.65)
                    } else {
                        Text("Not enough history").font(.subheadline).foregroundStyle(theme.muted)
                    }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .contentShape(Rectangle())
            .offset(x: reduceMotion ? 0 : slide)
            .simultaneousGesture(balanceSwipe)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .overlay(alignment: .top) {
            if portfolios.count > 1 {
                let first = min(max(0, activeIndex - 3), max(0, portfolios.count - 7))
                HStack(spacing: 4) {
                    ForEach(portfolios.dropFirst(first).prefix(7)) { item in
                        Capsule().fill(item.id == portfolio.id ? theme.text : theme.separator)
                            .frame(width: item.id == portfolio.id ? 11 : 4, height: 4)
                    }
                }
                .animation(reduceMotion || UITestMode.enabled ? nil : .easeOut(duration: 0.2), value: portfolio.id)
                .padding(.top, 2).allowsHitTesting(false).accessibilityHidden(true)
            }
        }
    }

    private var balanceSwipe: some Gesture {
        DragGesture(minimumDistance: 16)
            .updating($slide) { gesture, state, _ in
                let x = gesture.translation.width
                guard portfolios.count > 1, abs(x) > abs(gesture.translation.height) * 2 else { return }
                let next = activeIndex + (x < 0 ? 1 : -1)
                let distance: CGFloat = portfolios.indices.contains(next) ? 38 : 12
                state = min(distance, max(-distance, x * 0.34))
            }
            .onEnded { gesture in
                let x = gesture.translation.width
                guard abs(x) > abs(gesture.translation.height) * 2,
                      abs(x) > 52 || (abs(x) > 30 && abs(gesture.predictedEndTranslation.width) > 90) else { return }
                let next = activeIndex + (x < 0 ? 1 : -1)
                if portfolios.indices.contains(next) { select(portfolios[next]) }
            }
    }

    private func select(_ portfolio: Portfolio) {
        guard portfolio.id != self.portfolio.id else { return }
        if model.execute(.selectPortfolio(portfolio.id), showFeedback: false) { Feedback.tap() }
    }
}
