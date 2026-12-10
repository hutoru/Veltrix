import Foundation

enum PerpetualPair: String, CaseIterable, Identifiable, Codable, Sendable {
    case bitcoin = "BTCUSDT", ether = "ETHUSDT", solana = "SOLUSDT"

    var id: String { rawValue }
    var base: String { String(rawValue.dropLast(4)) }
    var title: String { base + "/USDT" }
    var assetID: String {
        switch self {
        case .bitcoin: return "bitcoin"
        case .ether: return "ethereum"
        case .solana: return "solana"
        }
    }
}

enum PerpetualInterval: String, CaseIterable, Identifiable, Sendable {
    case minute = "1", fiveMinutes = "5", fifteenMinutes = "15", thirtyMinutes = "30"
    case hour = "60", fourHours = "240", day = "D", week = "W", month = "M"

    var id: String { rawValue }
    var title: String {
        switch self {
        case .minute, .fiveMinutes, .fifteenMinutes, .thirtyMinutes: return rawValue + "m"
        case .hour: return "1H"
        case .fourHours: return "4H"
        case .day, .week, .month: return "1" + rawValue
        }
    }
}

struct PerpetualTicker: Sendable {
    let pair: PerpetualPair
    let updated: Date
    let last: Decimal
    let mark: Decimal
    let index: Decimal
    let changePercent: Decimal?
    let fundingRate: Decimal?
    let nextFunding: Date?
    let volume: Decimal?
    let openInterest: Decimal?

    func isFresh(at now: Date) -> Bool {
        let age = now.timeIntervalSince(updated)
        return age >= -5 && age <= 45
    }
}

actor FuturesMarketData {
    private let http: HTTPClient
    private var contracts: [PerpetualPair: (expires: Date, contract: FuturesContract)] = [:]
    private var latest: [PerpetualPair: PerpetualTicker] = [:]
    private var cooldown = Date.distantPast

    init(http: HTTPClient) { self.http = http }

    func ticker(_ pair: PerpetualPair) async throws -> PerpetualTicker {
        if let cached = latest[pair], cached.isFresh(at: Date()), Date().timeIntervalSince(cached.updated) < 2 { return cached }
        let envelope: Envelope<Rows<TickerRow>> = try await request("tickers", pair: pair)
        guard envelope.result?.category == "linear",
              let row = envelope.result?.list.first(where: { $0.symbol == pair.rawValue }),
              let timestamp = envelope.time, timestamp > 0 else { throw MarketError.invalidResponse }
        let ticker = PerpetualTicker(
            pair: pair,
            updated: Self.date(timestamp),
            last: try Self.price(row.lastPrice),
            mark: try Self.price(row.markPrice),
            index: try Self.price(row.indexPrice),
            changePercent: Self.decimal(row.price24hPcnt).flatMap { try? MoneyMath.multiply($0, 100) },
            fundingRate: Self.decimal(row.fundingRate),
            nextFunding: row.nextFundingTime.flatMap(Int64.init).flatMap { $0 > 0 ? Self.date($0) : nil },
            volume: Self.decimal(row.volume24h).flatMap { $0 >= 0 ? $0 : nil },
            openInterest: Self.decimal(row.openInterest).flatMap { $0 >= 0 ? $0 : nil }
        )
        if let cached = latest[pair], cached.updated > ticker.updated { return cached }
        latest[pair] = ticker
        return ticker
    }

    func contract(_ pair: PerpetualPair) async throws -> FuturesContract {
        if let cached = contracts[pair], cached.expires > Date() { return cached.contract }
        async let riskEnvelope: Envelope<Rows<RiskRow>> = request("risk-limit", pair: pair)
        let envelope: Envelope<Rows<ContractRow>> = try await request("instruments-info", pair: pair)
        guard envelope.result?.category == "linear",
              let row = envelope.result?.list.first(where: { $0.symbol == pair.rawValue }),
              row.contractType == "LinearPerpetual", row.status == "Trading",
              row.quoteCoin == "USDT", row.settleCoin == "USDT" else { throw MarketError.invalidResponse }
        let risk = try await riskEnvelope
        guard risk.result?.category == "linear", let rows = risk.result?.list,
              risk.result?.nextPageCursor?.isEmpty != false, rows.contains(where: { $0.symbol == pair.rawValue && $0.isLowestRisk == 1 })
        else { throw MarketError.invalidResponse }
        let tiers = try rows.filter { $0.symbol == pair.rawValue }.map { row in
            let deduction: Decimal
            if row.isLowestRisk == 1 && (row.mmDeduction ?? "").isEmpty {
                deduction = 0
            } else {
                guard let value = Self.decimal(row.mmDeduction) else { throw MarketError.invalidResponse }
                deduction = value
            }
            return FuturesRiskTier(limit: try Self.price(row.riskLimitValue), leverage: try Self.price(row.maxLeverage),
                                   maintenanceRate: try Self.price(row.maintenanceMargin), deduction: deduction)
        }.sorted { $0.limit < $1.limit }
        let contract = try FuturesContract(
            pair: pair, maximumLeverage: Self.price(row.leverageFilter.maxLeverage),
            quantityStep: Self.price(row.lotSizeFilter.qtyStep), minimumQuantity: Self.price(row.lotSizeFilter.minOrderQty),
            maximumMarketQuantity: Self.price(row.lotSizeFilter.maxMktOrderQty),
            minimumNotional: Self.price(row.lotSizeFilter.minNotionalValue), tiers: tiers
        )
        try contract.validate()
        contracts[pair] = (Date().addingTimeInterval(3_600), contract)
        return contract
    }

    func candles(_ pair: PerpetualPair, interval: PerpetualInterval) async throws -> [ChartSample] {
        let envelope: Envelope<CandleRows> = try await request("kline", pair: pair, options: [
            URLQueryItem(name: "interval", value: interval.rawValue),
            URLQueryItem(name: "limit", value: "120")
        ])
        guard let result = envelope.result, result.category == "linear", result.symbol == pair.rawValue else {
            throw MarketError.invalidResponse
        }
        var candles: [Date: ChartSample] = [:]
        for row in result.list {
            guard row.count >= 5, let timestamp = Int64(row[0]), timestamp > 0 else { continue }
            let date = Self.date(timestamp)
            let open = try Self.price(row[1])
            let high = try Self.price(row[2])
            let low = try Self.price(row[3])
            let close = try Self.price(row[4])
            guard high >= max(open, close), low <= min(open, close) else { throw MarketError.invalidResponse }
            candles[date] = ChartSample(date: date, close: close, open: open, high: high, low: low)
        }
        guard !candles.isEmpty else { throw MarketError.unavailable }
        return candles.values.sorted { $0.date < $1.date }
    }

    private func request<Result: Decodable>(_ path: String, pair: PerpetualPair,
                                             options: [URLQueryItem] = []) async throws -> Envelope<Result> {
        guard cooldown <= Date() else { throw MarketError.rateLimited }
        var url = URLComponents()
        url.scheme = "https"
        url.host = "api.bybit.com"
        url.path = "/v5/market/" + path
        url.queryItems = [URLQueryItem(name: "category", value: "linear"),
                          URLQueryItem(name: "symbol", value: pair.rawValue)] + options
        guard let endpoint = url.url else { throw MarketError.invalidResponse }
        let data = try await http.get(endpoint)
        let response = try JSONDecoder().decode(Envelope<Result>.self, from: data)
        if [10006, 10429].contains(response.retCode) {
            cooldown = Date().addingTimeInterval(60)
            throw MarketError.rateLimited
        }
        guard response.retCode == 0 else { throw MarketError.unavailable }
        return response
    }

    private static func decimal(_ raw: String?) -> Decimal? {
        guard let raw else { return nil }
        if raw.hasPrefix("-") { return MoneyMath.parse(String(raw.dropFirst()), separator: ".").map { -$0 } }
        return MoneyMath.parse(raw, separator: ".")
    }

    private static func price(_ raw: String) throws -> Decimal {
        guard let price = decimal(raw), price > 0 else { throw MarketError.invalidResponse }
        return price
    }

    private static func date(_ milliseconds: Int64) -> Date {
        Date(timeIntervalSince1970: Double(milliseconds) / 1_000)
    }

    private struct Envelope<Result: Decodable>: Decodable {
        let retCode: Int
        let result: Result?
        let time: Int64?
    }

    private struct Rows<Row: Decodable>: Decodable {
        let category: String?
        let list: [Row]
        let nextPageCursor: String?
    }

    private struct TickerRow: Decodable {
        let symbol: String
        let lastPrice: String
        let markPrice: String
        let indexPrice: String
        let price24hPcnt: String?
        let fundingRate: String?
        let nextFundingTime: String?
        let volume24h: String?
        let openInterest: String?
    }

    private struct ContractRow: Decodable {
        struct LeverageFilter: Decodable { let maxLeverage: String }
        struct LotSizeFilter: Decodable {
            let qtyStep: String
            let minOrderQty: String
            let maxMktOrderQty: String
            let minNotionalValue: String
        }

        let symbol: String
        let contractType: String
        let status: String
        let quoteCoin: String
        let settleCoin: String
        let leverageFilter: LeverageFilter
        let lotSizeFilter: LotSizeFilter
    }

    private struct RiskRow: Decodable {
        let symbol: String
        let riskLimitValue: String
        let maintenanceMargin: String
        let isLowestRisk: Int
        let maxLeverage: String
        let mmDeduction: String?
    }

    private struct CandleRows: Decodable {
        let category: String
        let symbol: String
        let list: [[String]]
    }
}
