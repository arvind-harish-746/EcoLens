import Foundation

struct NormalizedBbox: Equatable {
    let x1: Double
    let y1: Double
    let x2: Double
    let y2: Double
}

struct ScreenRect: Equatable {
    let left: CGFloat
    let top: CGFloat
    let right: CGFloat
    let bottom: CGFloat

    var width: CGFloat { max(0, right - left) }
    var height: CGFloat { max(0, bottom - top) }
    var centerX: CGFloat { (left + right) / 2.0 }
}

struct Recommendation: Equatable, Decodable {
    let category: String
    let action: String
    let binType: String
    let instruction: String
    let warning: String?

    enum CodingKeys: String, CodingKey {
        case category
        case action
        case binType = "bin_type"
        case instruction
        case warning
    }
}

struct DetectionItem: Equatable {
    let label: String
    let confidence: Double
    let bboxNormalized: NormalizedBbox
    let condition: String?
    let availableConditions: [String]
    let recommendation: Recommendation
}

struct AnalyzeResponse: Equatable {
    let success: Bool
    let location: String
    let imageWidth: Int
    let imageHeight: Int
    let results: [DetectionItem]
    let latencyMs: Int
}

struct TrackedOverlayItem: Identifiable, Equatable {
    let id: String
    let label: String
    let confidence: Double
    let smoothedBbox: NormalizedBbox
    let condition: String?
    let availableConditions: [String]
    let recommendation: Recommendation
    let lastSeenTimestamp: TimeInterval
}

enum ConnectionStatus: Equatable {
    case idle
    case connected
    case error
}

enum ServerUrlNormalizer {
    static let defaultPort = 5001
    // Typical iPhone Personal Hotspot subnet places the laptop at 172.20.10.x.
    static let defaultUrl = "http://172.20.10.2:5001"

    static func normalize(_ raw: String) -> String {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            .trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        if trimmed.isEmpty {
            return defaultUrl
        }

        let withScheme: String
        if trimmed.hasPrefix("http://") || trimmed.hasPrefix("https://") {
            withScheme = trimmed
        } else {
            withScheme = "http://\(trimmed)"
        }

        guard let schemeRange = withScheme.range(of: "://") else {
            return defaultUrl
        }
        let schemePrefix = String(withScheme[..<schemeRange.upperBound])
        let remainder = String(withScheme[schemeRange.upperBound...])
        let hostPort = remainder.split(separator: "/", maxSplits: 1, omittingEmptySubsequences: false)
            .first
            .map(String.init) ?? remainder

        if hostPort.contains(":") {
            return schemePrefix + hostPort
        } else {
            return "\(schemePrefix)\(hostPort):\(defaultPort)"
        }
    }
}
