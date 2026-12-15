import XCTest
@testable import EcoLens

final class OverlayGeometryTests: XCTestCase {

    func testNormalizeServerUrlHandlesBareIpAndPort() {
        XCTAssertEqual(ServerUrlNormalizer.normalize("172.20.10.2"), "http://172.20.10.2:5001")
        XCTAssertEqual(ServerUrlNormalizer.normalize("192.168.43.10:8080/"), "http://192.168.43.10:8080")
        XCTAssertEqual(ServerUrlNormalizer.normalize("http://172.20.10.2:5001/"), "http://172.20.10.2:5001")
    }

    func testDecodeAnalyzeResponseExtractsFields() throws {
        let json = """
        {
          "success": true,
          "location": "bengaluru",
          "image_size": {"width": 1200, "height": 896},
          "results": [
            {
              "object": {
                "label": "bottle",
                "confidence": 0.9524,
                "bbox": [501.36, 77.14, 700.99, 804.11],
                "bbox_normalized": [0.4178, 0.0861, 0.5842, 0.8974]
              },
              "condition": "unknown",
              "available_conditions": ["empty", "contaminated"],
              "recommendation": {
                "category": "dry_waste",
                "action": "recycle",
                "bin_type": "blue_dry",
                "instruction": "Confirm the bottle is empty and dry.",
                "warning": null
              }
            }
          ]
        }
        """

        let decoded = try EcoLensApiClient.decodeAnalyzeResponse(
            data: Data(json.utf8),
            latencyMs: 32
        )
        XCTAssertTrue(decoded.success)
        XCTAssertEqual(decoded.location, "bengaluru")
        XCTAssertEqual(decoded.imageWidth, 1200)
        XCTAssertEqual(decoded.imageHeight, 896)
        XCTAssertEqual(decoded.results.count, 1)
        let item = decoded.results[0]
        XCTAssertEqual(item.label, "bottle")
        XCTAssertEqual(item.recommendation.binType, "blue_dry")
        XCTAssertEqual(item.availableConditions, ["empty", "contaminated"])
        XCTAssertNil(item.recommendation.warning)
    }

    func testAspectFillMappingCropsHorizontalOverflowForPortraitPreview() {
        let rect = OverlayGeometry.mapNormalizedBboxToScreen(
            bbox: NormalizedBbox(x1: 0.5, y1: 0.25, x2: 0.75, y2: 0.75),
            imageWidth: 480,
            imageHeight: 640,
            viewWidth: 1080,
            viewHeight: 2400
        )
        XCTAssertEqual(rect.left, 540, accuracy: 0.5)
        XCTAssertEqual(rect.top, 600, accuracy: 0.5)
        XCTAssertEqual(rect.right, 990, accuracy: 0.5)
        XCTAssertEqual(rect.bottom, 1800, accuracy: 0.5)
    }

    func testSmoothAndMergeHoldsTransientDropAndSmoothsCoordinates() {
        let rec = Recommendation(
            category: "dry_waste",
            action: "recycle",
            binType: "blue_dry",
            instruction: "Recycle it",
            warning: nil
        )
        let first = OverlayGeometry.smoothAndMergeDetections(
            existing: [],
            incoming: [
                DetectionItem(
                    label: "bottle",
                    confidence: 0.9,
                    bboxNormalized: NormalizedBbox(x1: 0.2, y1: 0.2, x2: 0.4, y2: 0.6),
                    condition: "unknown",
                    availableConditions: ["empty"],
                    recommendation: rec
                )
            ],
            nowTimestamp: 10.0
        )
        XCTAssertEqual(first.count, 1)

        let second = OverlayGeometry.smoothAndMergeDetections(
            existing: first,
            incoming: [
                DetectionItem(
                    label: "bottle",
                    confidence: 0.92,
                    bboxNormalized: NormalizedBbox(x1: 0.3, y1: 0.2, x2: 0.5, y2: 0.6),
                    condition: "unknown",
                    availableConditions: ["empty"],
                    recommendation: rec
                )
            ],
            nowTimestamp: 10.2,
            alpha: 0.5
        )
        XCTAssertEqual(second.count, 1)
        XCTAssertEqual(second[0].id, first[0].id)
        XCTAssertEqual(second[0].smoothedBbox.x1, 0.25, accuracy: 0.001)

        let held = OverlayGeometry.smoothAndMergeDetections(
            existing: second,
            incoming: [],
            nowTimestamp: 10.5,
            holdSeconds: 0.55
        )
        XCTAssertEqual(held.count, 1)

        let expired = OverlayGeometry.smoothAndMergeDetections(
            existing: held,
            incoming: [],
            nowTimestamp: 10.9,
            holdSeconds: 0.55
        )
        XCTAssertTrue(expired.isEmpty)
    }
}
