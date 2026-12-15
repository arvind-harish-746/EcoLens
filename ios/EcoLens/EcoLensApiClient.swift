import Foundation

enum EcoLensApiError: LocalizedError {
    case invalidUrl(String)
    case httpError(Int, String)
    case serverError(String)
    case invalidPayload(String)

    var errorDescription: String? {
        switch self {
        case .invalidUrl(let url):
            return "Invalid server URL: \(url)"
        case .httpError(let code, let msg):
            return "HTTP \(code): \(msg)"
        case .serverError(let msg):
            return msg
        case .invalidPayload(let msg):
            return msg
        }
    }
}

private struct RawHealthResponse: Decodable {
    let status: String
}

private struct RawImageSize: Decodable {
    let width: Int
    let height: Int
}

private struct RawDetectedObject: Decodable {
    let label: String
    let confidence: Double
    let bboxNormalized: [Double]

    enum CodingKeys: String, CodingKey {
        case label
        case confidence
        case bboxNormalized = "bbox_normalized"
    }
}

private struct RawResultEntry: Decodable {
    let object: RawDetectedObject
    let condition: String?
    let availableConditions: [String]?
    let recommendation: Recommendation

    enum CodingKeys: String, CodingKey {
        case object
        case condition
        case availableConditions = "available_conditions"
        case recommendation
    }
}

private struct RawAnalyzeResponse: Decodable {
    let success: Bool
    let error: String?
    let location: String?
    let imageSize: RawImageSize?
    let results: [RawResultEntry]?

    enum CodingKeys: String, CodingKey {
        case success
        case error
        case location
        case imageSize = "image_size"
        case results
    }
}

final class EcoLensApiClient {
    private let session: URLSession

    init() {
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 3.5
        config.timeoutIntervalForResource = 5.0
        config.waitsForConnectivity = false
        self.session = URLSession(configuration: config)
    }

    func checkHealth(baseUrl: String) async throws -> Int {
        let normalized = ServerUrlNormalizer.normalize(baseUrl)
        guard let url = URL(string: "\(normalized)/health") else {
            throw EcoLensApiError.invalidUrl(normalized)
        }

        let start = CFAbsoluteTimeGetCurrent()
        var request = URLRequest(url: url)
        request.httpMethod = "GET"

        let (data, response) = try await session.data(for: request)
        let latencyMs = Int(((CFAbsoluteTimeGetCurrent() - start) * 1000.0).rounded())

        guard let http = response as? HTTPURLResponse else {
            throw EcoLensApiError.invalidPayload("Non-HTTP response")
        }
        guard (200..<300).contains(http.statusCode) else {
            let text = String(data: data, encoding: .utf8) ?? ""
            throw EcoLensApiError.httpError(http.statusCode, text)
        }

        let decoded = try JSONDecoder().decode(RawHealthResponse.self, from: data)
        guard decoded.status == "ok" else {
            throw EcoLensApiError.invalidPayload("Unexpected /health status: \(decoded.status)")
        }
        return latencyMs
    }

    func analyzeFrame(
        baseUrl: String,
        jpegData: Data,
        condition: String?,
        location: String
    ) async throws -> AnalyzeResponse {
        let normalized = ServerUrlNormalizer.normalize(baseUrl)
        guard let url = URL(string: "\(normalized)/api/analyze") else {
            throw EcoLensApiError.invalidUrl(normalized)
        }

        let boundary = "EcoLensBoundary-\(UUID().uuidString)"
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("multipart/form-data; boundary=\(boundary)", forHTTPHeaderField: "Content-Type")

        var body = Data()
        appendFormField(&body, boundary: boundary, name: "location", value: location.isEmpty ? "bengaluru" : location)
        if let cond = condition?.trimmingCharacters(in: .whitespacesAndNewlines), !cond.isEmpty {
            appendFormField(&body, boundary: boundary, name: "condition", value: cond)
        }
        appendFileField(&body, boundary: boundary, name: "image", filename: "frame.jpg", mimeType: "image/jpeg", fileData: jpegData)
        body.append("--\(boundary)--\r\n".data(using: .utf8)!)
        request.httpBody = body

        let start = CFAbsoluteTimeGetCurrent()
        let (data, response) = try await session.data(for: request)
        let latencyMs = Int(((CFAbsoluteTimeGetCurrent() - start) * 1000.0).rounded())

        guard let http = response as? HTTPURLResponse else {
            throw EcoLensApiError.invalidPayload("Non-HTTP response")
        }
        guard (200..<300).contains(http.statusCode) else {
            let text = String(data: data, encoding: .utf8) ?? ""
            throw EcoLensApiError.httpError(http.statusCode, text)
        }

        return try Self.decodeAnalyzeResponse(data: data, latencyMs: latencyMs)
    }

    static func decodeAnalyzeResponse(data: Data, latencyMs: Int = 0) throws -> AnalyzeResponse {
        let raw = try JSONDecoder().decode(RawAnalyzeResponse.self, from: data)
        guard raw.success else {
            throw EcoLensApiError.serverError(raw.error ?? "Analyze request failed")
        }

        let items: [DetectionItem] = (raw.results ?? []).compactMap { entry in
            let coords = entry.object.bboxNormalized
            guard coords.count == 4 else { return nil }
            return DetectionItem(
                label: entry.object.label,
                confidence: entry.object.confidence,
                bboxNormalized: NormalizedBbox(
                    x1: coords[0],
                    y1: coords[1],
                    x2: coords[2],
                    y2: coords[3]
                ),
                condition: entry.condition,
                availableConditions: entry.availableConditions ?? [],
                recommendation: entry.recommendation
            )
        }

        return AnalyzeResponse(
            success: true,
            location: raw.location ?? "bengaluru",
            imageWidth: raw.imageSize?.width ?? 0,
            imageHeight: raw.imageSize?.height ?? 0,
            results: items,
            latencyMs: latencyMs
        )
    }

    private func appendFormField(_ data: inout Data, boundary: String, name: String, value: String) {
        data.append("--\(boundary)\r\n".data(using: .utf8)!)
        data.append("Content-Disposition: form-data; name=\"\(name)\"\r\n\r\n".data(using: .utf8)!)
        data.append("\(value)\r\n".data(using: .utf8)!)
    }

    private func appendFileField(
        _ data: inout Data,
        boundary: String,
        name: String,
        filename: String,
        mimeType: String,
        fileData: Data
    ) {
        data.append("--\(boundary)\r\n".data(using: .utf8)!)
        data.append("Content-Disposition: form-data; name=\"\(name)\"; filename=\"\(filename)\"\r\n".data(using: .utf8)!)
        data.append("Content-Type: \(mimeType)\r\n\r\n".data(using: .utf8)!)
        data.append(fileData)
        data.append("\r\n".data(using: .utf8)!)
    }
}
