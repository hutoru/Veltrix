import XCTest
@testable import Veltrix

final class MarketTests: XCTestCase {
    func testPerpetualTickerKeepsMarketPricesSeparateAndUsesSourceTimestamp() async throws {
        let data = Data("""
        {"retCode":0,"time":1700000000000,"result":{"category":"linear","list":[
          {"symbol":"BTCUSDT","lastPrice":"47566.8","markPrice":"47565.68","indexPrice":"47583.9",
           "price24hPcnt":"-0.040895","fundingRate":"0.00005185","openInterest":""}]}}
        """.utf8)
        let transport = MockTransport(status: 200, data: data)
        let market = FuturesMarketData(http: HTTPClient(transport: transport))
        let ticker = try await market.ticker(.bitcoin)
        XCTAssertEqual(ticker.last, Decimal(string: "47566.8"))
        XCTAssertEqual(ticker.mark, Decimal(string: "47565.68"))
        XCTAssertEqual(ticker.index, Decimal(string: "47583.9"))
        XCTAssertEqual(ticker.changePercent, Decimal(string: "-4.0895"))
        XCTAssertEqual(ticker.fundingRate, Decimal(string: "0.00005185"))
        XCTAssertNil(ticker.openInterest)
        XCTAssertNil(ticker.volume)
        XCTAssertEqual(ticker.updated, Date(timeIntervalSince1970: 1_700_000_000))
        XCTAssertTrue(ticker.isFresh(at: Date(timeIntervalSince1970: 1_700_000_045)))
        XCTAssertFalse(ticker.isFresh(at: Date(timeIntervalSince1970: 1_700_000_046)))
        XCTAssertFalse(ticker.isFresh(at: Date(timeIntervalSince1970: 1_699_999_994)))
    }

    func testPerpetualCandlesAreChronologicalAndRequestSelectedInterval() async throws {
        let data = Data("""
        {"retCode":0,"result":{"symbol":"ETHUSDT","category":"linear","list":[
          ["1700000900000","100","105","98","101","2"],
          ["1700000000000","101","104","95","100","3"]]}}
        """.utf8)
        let transport = MockTransport(status: 200, data: data)
        let market = FuturesMarketData(http: HTTPClient(transport: transport))
        let candles = try await market.candles(.ether, interval: .fifteenMinutes)
        XCTAssertEqual(candles.map(\.close), [100, 101])
        XCTAssertEqual(candles.first?.open, 101)
        XCTAssertEqual(candles.last?.high, 105)
        let request = await transport.lastRequest
        let url = try XCTUnwrap(request?.url)
        XCTAssertEqual(url.path, "/v5/market/kline")
        let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems
        XCTAssertTrue(items?.contains(URLQueryItem(name: "interval", value: "15")) ?? false)
        XCTAssertTrue(items?.contains(URLQueryItem(name: "symbol", value: "ETHUSDT")) ?? false)
    }

    func testPerpetualRateLimitStopsSubsequentRequests() async throws {
        let transport = MockTransport(status: 200, data: Data(#"{"retCode":10006}"#.utf8))
        let market = FuturesMarketData(http: HTTPClient(transport: transport))
        for _ in 0..<2 {
            do {
                _ = try await market.ticker(.bitcoin)
                XCTFail("Expected cooldown")
            } catch {
                XCTAssertEqual(error as? MarketError, .rateLimited)
            }
        }
        let requests = await transport.requests
        XCTAssertEqual(requests, 1)
    }

    func testComparisonNormalizesObservedPricesOnTheirSharedWindow() throws {
        let assets = Array(Asset.cryptoCatalog.prefix(2))
        let start = Date(timeIntervalSince1970: 0)
        let first = MarketHistory(samples: [10, 50, 60, 40].enumerated().map {
            ChartSample(date: start.addingTimeInterval(3_600 * Double($0.offset)), close: Decimal($0.element))
        }, source: "Test quote history")
        let second = MarketHistory(samples: [100, 120, 80].enumerated().map {
            ChartSample(date: start.addingTimeInterval(3_600 * Double($0.offset + 1)), close: Decimal($0.element))
        }, source: "Test quote history")
        let lines = ComparisonSeries.make(assets: assets, histories: [assets[0].id: first, assets[1].id: second], range: .day)
        XCTAssertEqual(lines.count, 2)
        XCTAssertEqual(lines.first?.samples.map(\.close), [0, 20, -20])
        XCTAssertEqual(lines.first?.samples, lines.last?.samples)
        XCTAssertEqual(try XCTUnwrap(lines.first?.volatility), try XCTUnwrap(lines.last?.volatility), accuracy: 0.0001)
    }

    func testRateLimitHonorsRetryAfterWithoutMakingSecondRequest() async throws {
        let transport = MockTransport(status: 429, headers: ["Retry-After": "120"], data: Data())
        let client = HTTPClient(transport: transport)
        let url = try XCTUnwrap(URL(string: "https://example.test/quotes"))
        for _ in 0..<2 {
            do {
                _ = try await client.get(url)
                XCTFail("Expected backoff")
            } catch {
                XCTAssertEqual(error as? MarketError, .rateLimited)
            }
        }
        let count = await transport.requests
        XCTAssertEqual(count, 1)
    }

    func testOverlappingRequestsShareRetriesAfterTemporaryServerError() async throws {
        let transport = TemporaryFailureTransport()
        let client = HTTPClient(transport: transport)
        let url = try XCTUnwrap(URL(string: "https://example.test/history"))
        async let first = client.get(url)
        async let second = client.get(url)
        let (a, b) = try await (first, second)
        XCTAssertEqual(a, Data([1]))
        XCTAssertEqual(a, b)
        let requests = await transport.requests
        XCTAssertEqual(requests, 2)
    }

    private actor TemporaryFailureTransport: HTTPTransport {
        var requests = 0

        func load(_ request: URLRequest) async throws -> (Data, URLResponse) {
            requests += 1
            let status = requests == 1 ? 503 : 200
            let url = try XCTUnwrap(request.url)
            let response = try XCTUnwrap(HTTPURLResponse(url: url, statusCode: status, httpVersion: nil, headerFields: nil))
            return (Data([1]), response)
        }
    }

    func testConnectivityAndAccessDeniedSurfaceAsErrors() async throws {
        let url = try XCTUnwrap(URL(string: "https://example.test/quotes"))
        let denied = HTTPClient(transport: MockTransport(status: 401, data: Data()))
        do {
            _ = try await denied.get(url)
            XCTFail("Expected access denial")
        } catch { XCTAssertEqual(error as? MarketError, .accessDenied) }

        let offline = HTTPClient(transport: OfflineTransport())
        do {
            _ = try await offline.get(url)
            XCTFail("Expected connection error")
        } catch { XCTAssertEqual((error as? URLError)?.code, .notConnectedToInternet) }
    }

    func testProviderDecodesDecimalValuesAndDoesNotReplaceMissingFields() async throws {
        let response = Data("""
        [{"id":"bitcoin","current_price":345.0123456789,"price_change_percentage_24h":-1.25,
          "last_updated":"2026-03-05T12:08:58.966Z","price_change_24h":-4.5,
          "sparkline_in_7d":{"price":[340,347.25,345.0123456789]}},
         {"id":"ethereum","current_price":null}]
        """.utf8)
        let transport = MockTransport(status: 200, data: response)
        let provider = PublicMarketProvider(http: HTTPClient(transport: transport))
        let quotes = try await provider.quotes()
        XCTAssertEqual(quotes.first?.price, Decimal(string: "345.0123456789"))
        XCTAssertEqual(quotes.first?.change, Decimal(string: "-1.25"))
        XCTAssertNotNil(quotes.first?.updated)
        XCTAssertEqual(quotes.first?.change24hUSD, Decimal(string: "-4.5"))
        XCTAssertEqual(quotes.first?.sparkline, [340, Decimal(string: "347.25")!, Decimal(string: "345.0123456789")!])
        XCTAssertNil(quotes.last?.sparkline)
        XCTAssertNil(quotes.last?.price)
        let request = await transport.lastRequest
        XCTAssertEqual(request?.url?.path, "/api/v3/coins/markets")
    }

    func testCacheKeepsLastSavedQuotesAvailableOffline() async throws {
        let temp = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: temp) }
        let cache = MarketCache(directory: temp)
        await cache.write([Quote(id: "bitcoin", price: 123)], key: "quotes")
        let loaded = await MarketCache(directory: temp).read([Quote].self, key: "quotes")
        XCTAssertEqual(loaded?.value.first?.price, 123)
    }

    private actor MockTransport: HTTPTransport {
        let status: Int
        let headers: [String: String]
        let data: Data
        var requests = 0
        var lastRequest: URLRequest?

        init(status: Int, headers: [String: String] = [:], data: Data) {
            self.status = status
            self.headers = headers
            self.data = data
        }

        func load(_ request: URLRequest) async throws -> (Data, URLResponse) {
            requests += 1
            lastRequest = request
            let url = try XCTUnwrap(request.url)
            let response = try XCTUnwrap(HTTPURLResponse(url: url, statusCode: status, httpVersion: "HTTP/2", headerFields: headers))
            return (data, response)
        }
    }

    private struct OfflineTransport: HTTPTransport {
        func load(_ request: URLRequest) async throws -> (Data, URLResponse) {
            throw URLError(.notConnectedToInternet)
        }
    }
}
