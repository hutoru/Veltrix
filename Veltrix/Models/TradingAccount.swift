import Foundation

enum TradingAccount: String, CaseIterable, Identifiable, Codable, Sendable {
    case funding, spot, futures

    var id: String { rawValue }
    var title: String {
        switch self {
        case .funding: return "Funding account"
        case .spot: return "Spot account"
        case .futures: return "Futures account"
        }
    }
}

extension Portfolio {
    func balance(in account: TradingAccount) -> Decimal {
        switch account {
        case .funding: return fundingCash ?? 0
        case .spot: return cash
        case .futures: return futures?.balance ?? 0
        }
    }

    func transferable(from account: TradingAccount, quotes: [PerpetualPair: FuturesQuote] = [:],
                      at date: Date = Date()) throws -> Decimal {
        switch account {
        case .funding: return balance(in: account)
        case .spot: return try freeCash()
        case .futures:
            return try FuturesTradingEngine.withdrawable(in: futures ?? FuturesAccount(), quotes: quotes, at: date)
        }
    }

    mutating func transfer(_ amount: Decimal, from source: TradingAccount, to destination: TradingAccount,
                           quotes: [PerpetualPair: FuturesQuote], at date: Date) throws {
        guard source != destination else { throw SimulationError.invalidPair }
        try MoneyMath.quantity(amount)
        guard try transferable(from: source, quotes: quotes, at: date) >= amount else { throw SimulationError.insufficientCash }
        let remaining = try MoneyMath.subtract(balance(in: source), amount)
        let received = try MoneyMath.add(balance(in: destination), amount)
        setBalance(remaining, in: source)
        setBalance(received, in: destination)
    }

    mutating func setBalance(_ amount: Decimal, in account: TradingAccount) {
        switch account {
        case .funding: fundingCash = amount
        case .spot: cash = amount
        case .futures:
            var account = futures ?? FuturesAccount()
            account.balance = amount
            futures = account
        }
    }
}
