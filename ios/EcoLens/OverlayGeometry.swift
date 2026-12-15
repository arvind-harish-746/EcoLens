import CoreGraphics
import Foundation

enum OverlayGeometry {

    /// Maps a `NormalizedBbox` from an upright analyzed frame (`imageWidth` x `imageHeight`)
    /// into screen coordinates of an `AVCaptureVideoPreviewLayer` using `.resizeAspectFill`.
    static func mapNormalizedBboxToScreen(
        bbox: NormalizedBbox,
        imageWidth: Int,
        imageHeight: Int,
        viewWidth: CGFloat,
        viewHeight: CGFloat
    ) -> ScreenRect {
        guard imageWidth > 0, imageHeight > 0, viewWidth > 0, viewHeight > 0 else {
            return ScreenRect(left: 0, top: 0, right: 0, bottom: 0)
        }

        let imgW = CGFloat(imageWidth)
        let imgH = CGFloat(imageHeight)
        let scale = max(viewWidth / imgW, viewHeight / imgH)
        let dx = (viewWidth - imgW * scale) / 2.0
        let dy = (viewHeight - imgH * scale) / 2.0

        let rawLeft = (CGFloat(bbox.x1) * imgW * scale + dx).clamped(to: 0...viewWidth)
        let rawTop = (CGFloat(bbox.y1) * imgH * scale + dy).clamped(to: 0...viewHeight)
        let rawRight = (CGFloat(bbox.x2) * imgW * scale + dx).clamped(to: 0...viewWidth)
        let rawBottom = (CGFloat(bbox.y2) * imgH * scale + dy).clamped(to: 0...viewHeight)

        return ScreenRect(
            left: min(rawLeft, rawRight),
            top: min(rawTop, rawBottom),
            right: max(rawLeft, rawRight),
            bottom: max(rawTop, rawBottom)
        )
    }

    /// Matches incoming detections to existing tracked items by label + IoU/proximity,
    /// smooths boxes via EMA (`alpha`), and retains transiently dropped items for `holdSeconds`.
    static func smoothAndMergeDetections(
        existing: [TrackedOverlayItem],
        incoming: [DetectionItem],
        nowTimestamp: TimeInterval,
        holdSeconds: TimeInterval = 0.55,
        alpha: Double = 0.45
    ) -> [TrackedOverlayItem] {
        var unmatchedExisting = existing
        var merged: [TrackedOverlayItem] = []

        for (index, det) in incoming.enumerated() {
            var bestIdx: Int?
            var bestScore = -1.0

            for (i, candidate) in unmatchedExisting.enumerated() {
                if candidate.label.caseInsensitiveCompare(det.label) != .orderedSame {
                    continue
                }
                let overlap = bboxIoU(candidate.smoothedBbox, det.bboxNormalized)
                let dist = centerDistance(candidate.smoothedBbox, det.bboxNormalized)
                let score = overlap > 0.05 ? overlap + 1.0 : max(0.0, 1.0 - dist)
                if score > bestScore && (overlap > 0.05 || dist < 0.35) {
                    bestScore = score
                    bestIdx = i
                }
            }

            if let matchIdx = bestIdx {
                let prev = unmatchedExisting.remove(at: matchIdx)
                let smoothed = NormalizedBbox(
                    x1: lerp(prev.smoothedBbox.x1, det.bboxNormalized.x1, alpha),
                    y1: lerp(prev.smoothedBbox.y1, det.bboxNormalized.y1, alpha),
                    x2: lerp(prev.smoothedBbox.x2, det.bboxNormalized.x2, alpha),
                    y2: lerp(prev.smoothedBbox.y2, det.bboxNormalized.y2, alpha)
                )
                merged.append(
                    TrackedOverlayItem(
                        id: prev.id,
                        label: det.label,
                        confidence: det.confidence,
                        smoothedBbox: smoothed,
                        condition: det.condition,
                        availableConditions: det.availableConditions,
                        recommendation: det.recommendation,
                        lastSeenTimestamp: nowTimestamp
                    )
                )
            } else {
                merged.append(
                    TrackedOverlayItem(
                        id: "\(det.label)_\(Int(nowTimestamp * 1000))_\(index)",
                        label: det.label,
                        confidence: det.confidence,
                        smoothedBbox: det.bboxNormalized,
                        condition: det.condition,
                        availableConditions: det.availableConditions,
                        recommendation: det.recommendation,
                        lastSeenTimestamp: nowTimestamp
                    )
                )
            }
        }

        for stale in unmatchedExisting where (nowTimestamp - stale.lastSeenTimestamp) <= holdSeconds {
            merged.append(stale)
        }

        return merged
    }

    private static func lerp(_ a: Double, _ b: Double, _ alpha: Double) -> Double {
        a + (b - a) * alpha
    }

    private static func bboxIoU(_ a: NormalizedBbox, _ b: NormalizedBbox) -> Double {
        let ix1 = max(a.x1, b.x1)
        let iy1 = max(a.y1, b.y1)
        let ix2 = min(a.x2, b.x2)
        let iy2 = min(a.y2, b.y2)
        let iw = max(0.0, ix2 - ix1)
        let ih = max(0.0, iy2 - iy1)
        let inter = iw * ih
        if inter <= 0.0 { return 0.0 }
        let areaA = max(0.0, a.x2 - a.x1) * max(0.0, a.y2 - a.y1)
        let areaB = max(0.0, b.x2 - b.x1) * max(0.0, b.y2 - b.y1)
        let union = areaA + areaB - inter
        return union <= 0.0 ? 0.0 : inter / union
    }

    private static func centerDistance(_ a: NormalizedBbox, _ b: NormalizedBbox) -> Double {
        let ax = (a.x1 + a.x2) / 2.0
        let ay = (a.y1 + a.y2) / 2.0
        let bx = (b.x1 + b.x2) / 2.0
        let by = (b.y1 + b.y2) / 2.0
        let dx = ax - bx
        let dy = ay - by
        return (dx * dx + dy * dy).squareRoot()
    }
}

private extension CGFloat {
    func clamped(to range: ClosedRange<CGFloat>) -> CGFloat {
        min(max(self, range.lowerBound), range.upperBound)
    }
}
