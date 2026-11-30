import Foundation

struct WidgetData: Codable, Equatable {
    struct Row: Codable, Equatable {
        let ticker: String
        let detail: String
    }

    struct Wrapped: Codable, Equatable {
        let returnRate: String
        let profit: String
        let valueChange: String
        let bestAsset: String?
        let trades: Int
        let graph: [[Double]]
    }

    static let group = "group.app.veltrix.simulation"
    static var location: URL? {
        FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: group)?
            .appendingPathComponent("VeltrixWidget.json")
    }

    static var extensionInstalled: Bool {
        guard let plugins = Bundle.main.builtInPlugInsURL else { return false }
        return FileManager.default.fileExists(atPath: plugins.appendingPathComponent("VeltrixWidgets.appex/Info.plist").path)
    }

    let appearance: String
    let balance: String
    let change: String
    let assets: [Row]
    let favorites: [Row]
    let earn: [Row]
    let graph: [[Double]]
    let updated: Date
    var week: Wrapped? = nil
    var month: Wrapped? = nil

    static func load() -> Self? {
        guard let location, let bytes = try? Data(contentsOf: location) else { return nil }
        return try? JSONDecoder().decode(Self.self, from: bytes)
    }
}
