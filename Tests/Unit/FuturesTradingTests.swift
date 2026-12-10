import XCTest
@testable import Veltrix

final class FuturesTradingTests: XCTestCase {
    private let time = Date(timeIntervalSince1970: 1_800_000_000)
    private let fee = Decimal(1) / 1_000

    func testLegacySpotLedgerKeepsCashReservationsHoldingsAndHistory() throws {
        var old = Ledger.fresh(cash: 1_000, date: time)
        old = try TradingEngine.apply(.setPosition("ethereum", 2, 20), to: old, at: time, prices: ["ethereum": 20])
        old = try TradingEngine.apply(.limit(.buy, "bitcoin", 2, 100, 0), to: old, at: time)
        let archive = try SimulationBackup.export(old)
        let decoded = try SimulationBackup.load(archive)
        XCTAssertEqual(old, decoded)
        let original = decoded.portfolios[0]
        XCTAssertNil(original.fundingCash)
        XCTAssertNil(original.futures)
        XCTAssertEqual(try original.freeCash(), 800)
        XCTAssertEqual(try original.value(prices: ["ethereum": 20]), 1_040)
        XCTAssertThrowsError(try TradingEngine.apply(.moveAccountFunds(801, from: .spot, to: .funding), to: decoded))

        let id = UUID()
        let funding = try TradingEngine.apply(.moveAccountFunds(300, from: .spot, to: .funding), to: decoded, id: id)
        XCTAssertThrowsError(try TradingEngine.apply(.moveAccountFunds(300, from: .spot, to: .funding), to: funding, id: id))
        let moved = try TradingEngine.apply(.moveAccountFunds(100, from: .funding, to: .futures), to: funding)
        let portfolio = moved.portfolios[0]
        XCTAssertEqual(portfolio.balance(in: .spot), 700)
        XCTAssertEqual(portfolio.balance(in: .funding), 200)
        XCTAssertEqual(portfolio.balance(in: .futures), 100)
        XCTAssertEqual(try portfolio.freeCash(), 500)
        XCTAssertEqual(try portfolio.value(prices: ["ethereum": 20]), 1_040)
        XCTAssertEqual(portfolio.history, original.history)
        XCTAssertEqual(portfolio.positions, original.positions)
        XCTAssertEqual(portfolio.orders, original.orders)
        XCTAssertEqual(portfolio.entries.last?.externalFlow, 0)
        XCTAssertEqual(try SimulationBackup.load(SimulationBackup.export(moved)), moved)
    }

    func testIsolatedLongAddsAtWeightedEntryAndClosesHalfWithoutLosingRemainder() throws {
        var ledger = try funded(100)
        ledger = try open(.bitcoin, mode: .isolated, price: 100, ledger: ledger)
        ledger = try open(.bitcoin, mode: .isolated, price: 120, ledger: ledger)
        let account = try XCTUnwrap(ledger.portfolios[0].futures)
        let position = try XCTUnwrap(account.positions[.bitcoin])
        XCTAssertEqual(position.entryPrice, 110)
        XCTAssertEqual(position.quantity, 2)
        XCTAssertEqual(position.margin, 22)
        XCTAssertEqual(account.balance, Decimal(string: "99.78"))
        let price = quote(.bitcoin, last: 130, mark: 130)
        XCTAssertEqual(try position.unrealized(at: price), 40)
        XCTAssertEqual(try ledger.portfolios[0].transferable(from: .futures), Decimal(string: "77.78"))
        XCTAssertThrowsError(try TradingEngine.apply(.moveAccountFunds(78, from: .futures, to: .spot), to: ledger))
        let withdrawn = try TradingEngine.apply(.moveAccountFunds(20, from: .futures, to: .spot), to: ledger)
        XCTAssertEqual(withdrawn.portfolios[0].futures?.balance, Decimal(string: "79.78"))
        XCTAssertEqual(withdrawn.portfolios[0].balance(in: .spot), 20)
        XCTAssertEqual(withdrawn.portfolios[0].futures?.positions[.bitcoin], position)
        let closed = try TradingEngine.apply(.futures(.close(.bitcoin, quantity: 1)), to: ledger,
                                             at: time, futuresQuotes: [.bitcoin: price])
        let remainder = try XCTUnwrap(closed.portfolios[0].futures?.positions[.bitcoin])
        XCTAssertEqual(remainder.quantity, 1)
        XCTAssertEqual(remainder.margin, 11)
        XCTAssertEqual(remainder.entryNotional, 110)
        XCTAssertEqual(closed.portfolios[0].entries.last?.profit, Decimal(string: "19.87"))
        XCTAssertEqual(closed.portfolios[0].futures?.balance, Decimal(string: "119.65"))
        XCTAssertEqual(try SimulationBackup.load(SimulationBackup.export(closed)), closed)
    }

    func testShortStopLossUsesMarkForTriggerAndLastForFill() throws {
        let opened = try open(.bitcoin, side: .short, mode: .isolated, price: 100, ledger: funded(100))
        let initial = quote(.bitcoin, last: 100, mark: 100)
        let protected = try TradingEngine.apply(.futures(.protect(.bitcoin, takeProfit: 95, stopLoss: 105)), to: opened,
                                                at: time, futuresQuotes: [.bitcoin: initial])
        let market = quote(.bitcoin, last: 104, mark: 106)
        let settled = try TradingEngine.settleFutures(protected, quotes: [.bitcoin: market], prices: [:], at: time)
        XCTAssertEqual(settled.portfolios[0].entries.last?.kind, .futuresStopLoss)
        XCTAssertEqual(settled.portfolios[0].entries.last?.profit, Decimal(string: "-4.104"))
        XCTAssertTrue(settled.portfolios[0].futures?.positions.isEmpty == true)
        XCTAssertEqual(try TradingEngine.settleFutures(settled, quotes: [.bitcoin: market], prices: [:], at: time), settled)
    }

    func testCrossLiquidationRequiresAllMarksAndProtectsIsolatedCollateral() throws {
        var ledger = try open(.bitcoin, mode: .cross, price: 100, ledger: funded(60))
        ledger = try open(.ether, mode: .cross, price: 100, ledger: ledger,
                          other: [.bitcoin: quote(.bitcoin, last: 100, mark: 100)])
        ledger = try open(.solana, mode: .isolated, price: 100, ledger: ledger,
                          other: [.bitcoin: quote(.bitcoin, last: 100, mark: 100),
                                  .ether: quote(.ether, last: 100, mark: 100)])
        let falling = quote(.bitcoin, last: 10, mark: 10)
        XCTAssertThrowsError(try TradingEngine.apply(.moveAccountFunds(1, from: .futures, to: .funding),
                                                     to: ledger, at: time, futuresQuotes: [.bitcoin: falling])) {
            XCTAssertEqual($0 as? SimulationError, .missingQuote)
        }
        XCTAssertEqual(try TradingEngine.settleFutures(ledger, quotes: [.bitcoin: falling], prices: [:], at: time), ledger)
        let reopened = try SimulationBackup.load(SimulationBackup.export(ledger))
        let quotes = [.bitcoin: falling, PerpetualPair.ether: quote(.ether, last: 100, mark: 100)]
        let settled = try TradingEngine.settleFutures(reopened, quotes: quotes, prices: [:], at: time)
        XCTAssertEqual(Set(settled.portfolios[0].futures?.positions.keys.map { $0 } ?? []), [.solana])
        XCTAssertEqual(settled.portfolios[0].futures?.balance, 10)
        XCTAssertEqual(settled.portfolios[0].entries.filter { $0.kind == .futuresLiquidation }.count, 2)
        XCTAssertEqual(try SimulationBackup.load(SimulationBackup.export(settled)), settled)
    }

    func testOpeningRejectsStaleWrongPairAndUnsupportedQuantity() throws {
        let ledger = try funded(100)
        for observed in [quote(.ether, last: 100, mark: 100), quote(.bitcoin, last: 100, mark: 100, age: 46)] {
            XCTAssertThrowsError(try TradingEngine.apply(
                .futures(.open(request(.bitcoin, mode: .isolated))), to: ledger, at: time,
                futuresQuotes: [.bitcoin: observed])) {
                XCTAssertEqual($0 as? SimulationError, .missingQuote)
            }
        }
        let price = quote(.bitcoin, last: 100, mark: 100)
        XCTAssertThrowsError(try TradingEngine.apply(
            .futures(.open(request(.bitcoin, mode: .isolated, quantity: Decimal(string: "1.0001")!))),
            to: ledger, at: time, futuresQuotes: [.bitcoin: price]))
    }

    func testSettlesInLocalUSDUsingObservedTetherRateAndLosesOnlyIsolatedMargin() throws {
        let ledger = try funded(100)
        let rate = Decimal(9) / 10
        let opened = try TradingEngine.apply(.futures(.open(request(.bitcoin, mode: .isolated))),
                                             to: ledger, at: time,
                                             futuresQuotes: [.bitcoin: quote(.bitcoin, last: 100, mark: 100, rate: rate)])
        let position = try XCTUnwrap(opened.portfolios[0].futures?.positions[.bitcoin])
        XCTAssertEqual(position.margin, 9)
        XCTAssertEqual(opened.portfolios[0].futures?.balance, Decimal(string: "99.91"))
        let liquidated = try TradingEngine.settleFutures(opened, quotes: [
            .bitcoin: quote(.bitcoin, last: 20, mark: 15, rate: rate)
        ], prices: [:], at: time)
        XCTAssertEqual(liquidated.portfolios[0].futures?.balance, Decimal(string: "90.91"))
        XCTAssertEqual(liquidated.portfolios[0].entries.last?.profit, -9)
        XCTAssertEqual(liquidated.portfolios[0].entries.last?.fee, 0)
    }

    private func funded(_ amount: Decimal) throws -> Ledger {
        try TradingEngine.apply(.moveAccountFunds(amount, from: .spot, to: .futures),
                                to: .fresh(cash: amount, date: time), at: time)
    }

    private func request(_ pair: PerpetualPair, side: FuturesSide = .long, mode: FuturesMarginMode,
                         quantity: Decimal = 1) -> FuturesOpenRequest {
        let tier = FuturesRiskTier(limit: 100_000, leverage: 100, maintenanceRate: Decimal(1) / 200, deduction: 0)
        let contract = FuturesContract(pair: pair, maximumLeverage: 100, quantityStep: Decimal(1) / 1_000,
                                       minimumQuantity: Decimal(1) / 1_000, maximumMarketQuantity: 100,
                                       minimumNotional: 5, tiers: [tier])
        return FuturesOpenRequest(contract: contract, side: side, mode: mode, leverage: 10,
                                  quantity: quantity, feeRate: fee)
    }

    private func open(_ pair: PerpetualPair, side: FuturesSide = .long, mode: FuturesMarginMode, price: Decimal,
                      ledger: Ledger, other: [PerpetualPair: FuturesQuote] = [:]) throws -> Ledger {
        var quotes = other
        quotes[pair] = quote(pair, last: price, mark: price)
        return try TradingEngine.apply(.futures(.open(request(pair, side: side, mode: mode))),
                                       to: ledger, at: time, futuresQuotes: quotes)
    }

    private func quote(_ pair: PerpetualPair, last: Decimal, mark: Decimal, rate: Decimal = 1,
                       age: TimeInterval = 0) -> FuturesQuote {
        let ticker = PerpetualTicker(pair: pair, updated: time.addingTimeInterval(-age), last: last, mark: mark, index: mark,
                                    changePercent: nil, fundingRate: nil, nextFunding: nil, volume: nil, openInterest: nil)
        return FuturesQuote(ticker: ticker, usdPerUSDT: rate)
    }
}
