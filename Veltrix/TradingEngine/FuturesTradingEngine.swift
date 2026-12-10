import Foundation

enum FuturesSide: String, CaseIterable, Identifiable, Codable, Sendable {
    case long, short
    var id: String { rawValue }
    var sign: Decimal { self == .long ? 1 : -1 }
}

enum FuturesMarginMode: String, CaseIterable, Identifiable, Codable, Sendable {
    case isolated, cross
    var id: String { rawValue }
}

struct FuturesRiskTier: Codable, Equatable, Sendable {
    let limit: Decimal
    let leverage: Decimal
    let maintenanceRate: Decimal
    let deduction: Decimal
}

struct FuturesContract: Codable, Equatable, Sendable {
    let pair: PerpetualPair
    let maximumLeverage: Decimal
    let quantityStep: Decimal
    let minimumQuantity: Decimal
    let maximumMarketQuantity: Decimal
    let minimumNotional: Decimal
    let tiers: [FuturesRiskTier]

    func validate() throws {
        for value in [maximumLeverage, quantityStep, minimumQuantity, maximumMarketQuantity, minimumNotional] {
            try MoneyMath.quantity(value)
        }
        guard maximumMarketQuantity >= minimumQuantity, !tiers.isEmpty else { throw SimulationError.invalidBackup }
        var previousLimit: Decimal = 0
        var previousRate: Decimal = 0
        for tier in tiers {
            guard !tier.limit.isNaN, !tier.leverage.isNaN, !tier.maintenanceRate.isNaN, !tier.deduction.isNaN,
                  tier.limit > previousLimit, tier.leverage >= 1, tier.maintenanceRate > 0,
                  tier.maintenanceRate >= previousRate, tier.maintenanceRate < 1, tier.deduction >= 0
            else { throw SimulationError.invalidBackup }
            previousLimit = tier.limit
            previousRate = tier.maintenanceRate
        }
    }

    func supportsQuantity(_ amount: Decimal) throws -> Bool {
        try MoneyMath.quantity(amount)
        let steps = MoneyMath.round(try MoneyMath.divide(amount, quantityStep), scale: 0, mode: .down)
        return try MoneyMath.multiply(steps, quantityStep) == amount
    }

    func tier(for notional: Decimal) -> FuturesRiskTier {
        tiers.first { notional <= $0.limit } ?? tiers[tiers.count - 1]
    }
}

struct FuturesPosition: Codable, Equatable, Identifiable, Sendable {
    let id: UUID
    let side: FuturesSide
    let mode: FuturesMarginMode
    let leverage: Int
    let opened: Date
    var contract: FuturesContract
    var quantity: Decimal
    var entryNotional: Decimal
    var margin: Decimal
    var exitFeeRate: Decimal
    var takeProfit: Decimal?
    var stopLoss: Decimal?

    var pair: PerpetualPair { contract.pair }
    var entryPrice: Decimal? { try? MoneyMath.divide(entryNotional, quantity) }

    func pnl(at mark: Decimal) throws -> Decimal {
        try MoneyMath.multiply(side.sign, MoneyMath.subtract(MoneyMath.quotedUSD(quantity, at: mark), entryNotional))
    }

    func maintenance(at mark: Decimal) throws -> Decimal {
        let notional = try MoneyMath.quotedUSD(quantity, at: mark)
        let tier = contract.tier(for: notional)
        let maintenance = try MoneyMath.subtract(MoneyMath.multiply(notional, tier.maintenanceRate), tier.deduction)
        let exitFee = try MoneyMath.multiply(notional, exitFeeRate)
        return try MoneyMath.add(max(0, maintenance), exitFee)
    }

    func unrealized(at quote: FuturesQuote) throws -> Decimal {
        try quote.usd(pnl(at: quote.mark))
    }

    func roe(at quote: FuturesQuote) throws -> Decimal {
        try MoneyMath.multiply(MoneyMath.divide(unrealized(at: quote), margin), 100)
    }
}

struct FuturesAccount: Codable, Equatable, Sendable {
    var balance: Decimal = 0
    var positions: [PerpetualPair: FuturesPosition] = [:]

    func validate() throws {
        try MoneyMath.nonnegative(balance)
        guard try isolatedMargin() <= balance,
              Set(positions.values.map(\.id)).count == positions.count else { throw SimulationError.invalidBackup }
        for (pair, position) in positions {
            try position.contract.validate()
            try MoneyMath.quantity(position.entryNotional)
            try MoneyMath.quantity(position.margin)
            guard pair == position.pair, try position.contract.supportsQuantity(position.quantity),
                  (1...100).contains(position.leverage), !position.exitFeeRate.isNaN,
                  position.exitFeeRate >= 0, position.exitFeeRate < 1 else { throw SimulationError.invalidBackup }
            for value in [position.takeProfit, position.stopLoss].compactMap({ $0 }) { try MoneyMath.quantity(value) }
        }
    }

    func usedMargin() throws -> Decimal {
        try positions.values.map(\.margin).sorted().reduce(0, MoneyMath.add)
    }

    func isolatedMargin() throws -> Decimal {
        try positions.values.filter { $0.mode == .isolated }.map(\.margin).sorted().reduce(0, MoneyMath.add)
    }
}

struct FuturesOpenRequest: Sendable {
    let contract: FuturesContract
    let side: FuturesSide
    let mode: FuturesMarginMode
    let leverage: Int
    let quantity: Decimal
    let feeRate: Decimal
}

enum FuturesAction: Sendable {
    case open(FuturesOpenRequest)
    case close(PerpetualPair, quantity: Decimal?)
    case protect(PerpetualPair, takeProfit: Decimal?, stopLoss: Decimal?)
    case addMargin(PerpetualPair, Decimal)
}

struct FuturesQuote: Sendable {
    let ticker: PerpetualTicker
    let usdPerUSDT: Decimal

    var mark: Decimal { ticker.mark }
    var last: Decimal { ticker.last }

    func usd(_ value: Decimal) throws -> Decimal {
        MoneyMath.round(try MoneyMath.multiply(value, usdPerUSDT), scale: 12)
    }
}

enum FuturesTradingEngine {
    struct Fill {
        let position: FuturesPosition
        let quantity: Decimal
        let notional: Decimal
        let fee: Decimal
        let profit: Decimal
    }

    static func unrealized(in account: FuturesAccount, quotes: [PerpetualPair: FuturesQuote], at date: Date) throws -> Decimal {
        try account.positions.values.sorted { $0.pair.rawValue < $1.pair.rawValue }.reduce(0) { total, position in
            try MoneyMath.addValuation(total, position.unrealized(at: observed(position.pair, quotes, date)))
        }
    }

    static func available(in account: FuturesAccount, quotes: [PerpetualPair: FuturesQuote], at date: Date) throws -> Decimal {
        let cross = account.positions.values.filter { $0.mode == .cross }
        let pnl = try cross.sorted { $0.pair.rawValue < $1.pair.rawValue }.reduce(Decimal.zero) { total, position in
            try MoneyMath.add(total, position.unrealized(at: observed(position.pair, quotes, date)))
        }
        let bookedFree = try MoneyMath.subtract(account.balance, account.usedMargin())
        return try max(0, MoneyMath.add(bookedFree, min(0, pnl)))
    }

    static func withdrawable(in account: FuturesAccount, quotes: [PerpetualPair: FuturesQuote], at date: Date) throws -> Decimal {
        let free = try available(in: account, quotes: quotes, at: date)
        let crossPositions = account.positions.values.filter { $0.mode == .cross }
        guard free > 0, let cross = crossPositions.min(by: { $0.pair.rawValue < $1.pair.rawValue }) else { return free }
        let quote = try observed(cross.pair, quotes, date)
        let collateral = try riskCollateral(for: cross, account: account, quotes: quotes, at: date)
        let equity = try MoneyMath.add(collateral, cross.unrealized(at: quote))
        let threshold = try quote.usd(cross.maintenance(at: quote.mark))
        let headroom = try MoneyMath.subtract(equity, threshold)
        let quantum = try MoneyMath.divide(1, 1_000_000_000_000)
        return try min(free, max(0, MoneyMath.subtract(headroom, quantum)))
    }

    static func open(_ request: FuturesOpenRequest, id: UUID, account: inout FuturesAccount,
                     quotes: [PerpetualPair: FuturesQuote], at date: Date) throws -> Fill {
        let contract = request.contract
        try contract.validate()
        let quote = try observed(contract.pair, quotes, date)
        guard (1...100).contains(request.leverage), Decimal(request.leverage) <= contract.maximumLeverage,
              try contract.supportsQuantity(request.quantity), request.quantity >= contract.minimumQuantity,
              request.quantity <= contract.maximumMarketQuantity else { throw SimulationError.invalidAmount }
        let notional = try MoneyMath.quotedUSD(request.quantity, at: quote.last)
        guard notional >= contract.minimumNotional else { throw SimulationError.invalidAmount }
        var position = account.positions[contract.pair] ?? FuturesPosition(
            id: id, side: request.side, mode: request.mode, leverage: request.leverage, opened: date,
            contract: contract, quantity: 0, entryNotional: 0, margin: 0, exitFeeRate: request.feeRate)
        guard position.side == request.side, position.mode == request.mode,
              position.leverage == request.leverage else { throw SimulationError.futuresPositionConflict }
        let quantity = try MoneyMath.add(position.quantity, request.quantity)
        let riskNotional = try MoneyMath.quotedUSD(quantity, at: max(quote.last, quote.mark))
        guard riskNotional <= (contract.tiers.last?.limit ?? 0),
              Decimal(request.leverage) <= contract.tier(for: riskNotional).leverage
        else { throw SimulationError.invalidAmount }
        let usdNotional = try quote.usd(notional)
        let margin = MoneyMath.round(try MoneyMath.divide(usdNotional, Decimal(request.leverage)), scale: 12, mode: .up)
        try MoneyMath.quantity(margin)
        let fee = try commission(usdNotional, request.feeRate)
        guard let highestMaintenance = contract.tiers.last?.maintenanceRate,
              try MoneyMath.add(highestMaintenance, request.feeRate) < 1 else { throw SimulationError.invalidAmount }
        guard try available(in: account, quotes: quotes, at: date) >= MoneyMath.add(margin, fee)
        else { throw SimulationError.insufficientCash }
        position.contract = contract
        position.quantity = quantity
        position.entryNotional = try MoneyMath.add(position.entryNotional, notional)
        position.margin = try MoneyMath.add(position.margin, margin)
        position.exitFeeRate = request.feeRate

        var next = account
        next.balance = try MoneyMath.subtract(account.balance, fee)
        next.positions[contract.pair] = position
        guard try !shouldLiquidate(position, account: next, quotes: quotes, at: date)
        else { throw SimulationError.insufficientCash }
        account = next
        return Fill(position: position, quantity: request.quantity, notional: usdNotional, fee: fee, profit: -fee)
    }

    static func close(_ pair: PerpetualPair, quantity: Decimal?, account: inout FuturesAccount,
                      quotes: [PerpetualPair: FuturesQuote], at date: Date) throws -> Fill {
        guard let position = account.positions[pair] else { throw SimulationError.missingRecord }
        let quote = try observed(pair, quotes, date)
        let units = quantity ?? position.quantity
        guard units <= position.quantity, try position.contract.supportsQuantity(units) else {
            throw SimulationError.invalidAmount
        }
        let remaining = try MoneyMath.subtract(position.quantity, units)
        if remaining > 0 {
            guard units >= position.contract.minimumQuantity, remaining >= position.contract.minimumQuantity
            else { throw SimulationError.invalidAmount }
        }
        return try close(position, units: units, price: quote.last, quote: quote, account: &account)
    }

    static func settle(account: inout FuturesAccount, quotes: [PerpetualPair: FuturesQuote],
                       at date: Date) throws -> [(fill: Fill, kind: OperationKind)] {
        var next = account
        var events: [(Fill, OperationKind)] = []
        let positions = account.positions.values.sorted { $0.pair.rawValue < $1.pair.rawValue }
        for position in positions where position.mode == .isolated {
            guard let quote = try? observed(position.pair, quotes, date),
                  try shouldLiquidate(position, account: next, quotes: quotes, at: date) else { continue }
            let fill = try close(position, units: position.quantity, price: quote.mark, quote: quote, account: &next)
            events.append((fill, .futuresLiquidation))
        }
        let cross = positions.filter { $0.mode == .cross }
        if let position = cross.first, cross.allSatisfy({ (try? observed($0.pair, quotes, date)) != nil }),
           try shouldLiquidate(position, account: next, quotes: quotes, at: date) {
            var priced: [(position: FuturesPosition, quote: FuturesQuote, pnl: Decimal)] = []
            for position in cross {
                let quote = try observed(position.pair, quotes, date)
                let pnl = try position.unrealized(at: quote)
                priced.append((position, quote, pnl))
            }
            // Apply gains before capped losses. Stable tie-breaks keep journal order reproducible.
            priced.sort { left, right in
                if left.pnl != right.pnl { return left.pnl > right.pnl }
                return left.position.pair.rawValue < right.position.pair.rawValue
            }
            for (position, quote, _) in priced {
                let fill = try close(position, units: position.quantity, price: quote.mark, quote: quote, account: &next)
                events.append((fill, .futuresLiquidation))
            }
        }
        for position in positions where next.positions[position.pair] != nil {
            guard let quote = try? observed(position.pair, quotes, date) else { continue }
            let stop = position.stopLoss.map { position.side == .long ? quote.mark <= $0 : quote.mark >= $0 } ?? false
            let target = position.takeProfit.map { position.side == .long ? quote.mark >= $0 : quote.mark <= $0 } ?? false
            if stop || target {
                let fill = try close(position, units: position.quantity, price: quote.last, quote: quote, account: &next)
                events.append((fill, stop ? .futuresStopLoss : .futuresTakeProfit))
            }
        }
        account = next
        return events
    }

    static func setProtection(_ pair: PerpetualPair, takeProfit: Decimal?, stopLoss: Decimal?,
                              account: inout FuturesAccount, quotes: [PerpetualPair: FuturesQuote], at date: Date) throws {
        guard var position = account.positions[pair] else { throw SimulationError.missingRecord }
        let mark = try observed(pair, quotes, date).mark
        if let takeProfit {
            try MoneyMath.quantity(takeProfit)
            guard position.side == .long ? takeProfit > mark : takeProfit < mark else { throw SimulationError.invalidAmount }
        }
        if let stopLoss {
            try MoneyMath.quantity(stopLoss)
            guard position.side == .long ? stopLoss < mark : stopLoss > mark else { throw SimulationError.invalidAmount }
        }
        position.takeProfit = takeProfit
        position.stopLoss = stopLoss
        account.positions[pair] = position
    }

    static func addMargin(_ amount: Decimal, to pair: PerpetualPair, account: inout FuturesAccount,
                          quotes: [PerpetualPair: FuturesQuote], at date: Date) throws {
        try MoneyMath.quantity(amount)
        guard var position = account.positions[pair], position.mode == .isolated else { throw SimulationError.missingRecord }
        _ = try observed(pair, quotes, date)
        guard try available(in: account, quotes: quotes, at: date) >= amount else { throw SimulationError.insufficientCash }
        position.margin = try MoneyMath.add(position.margin, amount)
        account.positions[pair] = position
    }

    static func liquidationPrice(for position: FuturesPosition, account: FuturesAccount,
                                 quotes: [PerpetualPair: FuturesQuote], at date: Date) throws -> Decimal? {
        let quote = try observed(position.pair, quotes, date)
        let usdCollateral = try riskCollateral(for: position, account: account, quotes: quotes, at: date)
        let collateral = try MoneyMath.divide(usdCollateral, quote.usdPerUSDT)
        if position.side == .long, collateral >= position.entryNotional { return nil }
        let numeratorBase = try MoneyMath.subtract(MoneyMath.multiply(position.side.sign, position.entryNotional), collateral)
        var previousLimit: Decimal = 0
        for (index, tier) in position.contract.tiers.enumerated() {
            let exitRate = try MoneyMath.add(tier.maintenanceRate, position.exitFeeRate)
            let divisor = try MoneyMath.subtract(position.side.sign, exitRate)
            guard divisor != 0 else { continue }
            let notional = try MoneyMath.divide(MoneyMath.subtract(numeratorBase, tier.deduction), divisor)
            if notional > previousLimit, notional <= tier.limit || index == position.contract.tiers.count - 1 {
                return try MoneyMath.divide(notional, position.quantity)
            }
            previousLimit = tier.limit
        }
        return nil
    }

    private static func close(_ position: FuturesPosition, units: Decimal, price: Decimal,
                              quote: FuturesQuote, account: inout FuturesAccount) throws -> Fill {
        let full = units == position.quantity
        let ratio = full ? 1 : try MoneyMath.divide(units, position.quantity)
        let basis = full ? position.entryNotional : try prorate(position.entryNotional, ratio)
        let margin = full ? position.margin : try prorate(position.margin, ratio)
        let notional = try MoneyMath.quotedUSD(units, at: price)
        let usdNotional = try quote.usd(notional)
        let fee = try commission(usdNotional, position.exitFeeRate)
        let gross = try quote.usd(MoneyMath.multiply(position.side.sign, MoneyMath.subtract(notional, basis)))
        let lossLimit = position.mode == .isolated ? margin : try MoneyMath.subtract(account.balance, account.isolatedMargin())
        let payablePnL = max(gross, -lossLimit)
        let paidFee = try min(fee, MoneyMath.add(lossLimit, payablePnL))
        let profit = try MoneyMath.subtract(payablePnL, paidFee)
        let balance = try MoneyMath.add(account.balance, profit)
        if full {
            account.positions[position.pair] = nil
        } else {
            var remaining = position
            remaining.quantity = try MoneyMath.subtract(position.quantity, units)
            remaining.entryNotional = try MoneyMath.subtract(position.entryNotional, basis)
            remaining.margin = try MoneyMath.subtract(position.margin, margin)
            account.positions[position.pair] = remaining
        }
        account.balance = balance
        return Fill(position: position, quantity: units, notional: usdNotional, fee: paidFee, profit: profit)
    }

    private static func prorate(_ value: Decimal, _ ratio: Decimal) throws -> Decimal {
        MoneyMath.round(try MoneyMath.multiply(value, ratio), scale: 12, mode: .down)
    }

    private static func shouldLiquidate(_ position: FuturesPosition, account: FuturesAccount,
                                        quotes: [PerpetualPair: FuturesQuote], at date: Date) throws -> Bool {
        let quote = try observed(position.pair, quotes, date)
        let collateral = try riskCollateral(for: position, account: account, quotes: quotes, at: date)
        return try MoneyMath.add(collateral, position.unrealized(at: quote)) <= quote.usd(position.maintenance(at: quote.mark))
    }

    private static func riskCollateral(for position: FuturesPosition, account: FuturesAccount,
                                       quotes: [PerpetualPair: FuturesQuote], at date: Date) throws -> Decimal {
        if position.mode == .isolated { return position.margin }
        let free = try MoneyMath.subtract(account.balance, account.isolatedMargin())
        let others = account.positions.values.filter { $0.mode == .cross && $0.pair != position.pair }
        return try others.sorted { $0.pair.rawValue < $1.pair.rawValue }.reduce(free) { total, other in
            let quote = try observed(other.pair, quotes, date)
            return try MoneyMath.add(total, MoneyMath.subtract(other.unrealized(at: quote),
                                                               quote.usd(other.maintenance(at: quote.mark))))
        }
    }

    private static func commission(_ notional: Decimal, _ rate: Decimal) throws -> Decimal {
        guard !rate.isNaN, rate >= 0, rate < 1 else { throw SimulationError.invalidAmount }
        return MoneyMath.round(try MoneyMath.multiply(notional, rate), scale: 12)
    }

    private static func observed(_ pair: PerpetualPair, _ quotes: [PerpetualPair: FuturesQuote],
                                 _ date: Date) throws -> FuturesQuote {
        guard let quote = quotes[pair], quote.ticker.pair == pair, quote.ticker.isFresh(at: date),
              !quote.usdPerUSDT.isNaN, quote.usdPerUSDT > 0,
              !quote.mark.isNaN, !quote.last.isNaN, quote.mark > 0, quote.last > 0
        else { throw SimulationError.missingQuote }
        return quote
    }
}
