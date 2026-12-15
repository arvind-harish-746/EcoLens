package com.ecolens.ar

import kotlin.math.max
import kotlin.math.min

object OverlayGeometry {

    /**
     * Maps a [NormalizedBbox] from an upright analyzed frame ([imageWidth] x [imageHeight])
     * into screen coordinates of a `PreviewView` using `FILL_CENTER` aspect-fill scaling.
     */
    fun mapNormalizedBboxToScreen(
        bbox: NormalizedBbox,
        imageWidth: Int,
        imageHeight: Int,
        viewWidth: Float,
        viewHeight: Float,
    ): ScreenRect {
        if (imageWidth <= 0 || imageHeight <= 0 || viewWidth <= 0f || viewHeight <= 0f) {
            return ScreenRect(0f, 0f, 0f, 0f)
        }

        val imgW = imageWidth.toFloat()
        val imgH = imageHeight.toFloat()
        val scale = max(viewWidth / imgW, viewHeight / imgH)
        val dx = (viewWidth - imgW * scale) / 2f
        val dy = (viewHeight - imgH * scale) / 2f

        val left = (bbox.x1 * imgW * scale + dx).coerceIn(0f, viewWidth)
        val top = (bbox.y1 * imgH * scale + dy).coerceIn(0f, viewHeight)
        val right = (bbox.x2 * imgW * scale + dx).coerceIn(0f, viewWidth)
        val bottom = (bbox.y2 * imgH * scale + dy).coerceIn(0f, viewHeight)

        return ScreenRect(
            left = min(left, right),
            top = min(top, bottom),
            right = max(left, right),
            bottom = max(top, bottom),
        )
    }

    /**
     * Matches incoming detections to existing tracked overlays by label + IoU, applies EMA
     * smoothing to bounding boxes to reduce AR jitter, and holds vanished items for [holdMs].
     */
    fun smoothAndMergeDetections(
        existing: List<TrackedOverlayItem>,
        incoming: List<DetectionItem>,
        nowMs: Long,
        holdMs: Long = 550L,
        alpha: Float = 0.45f,
    ): List<TrackedOverlayItem> {
        val unmatchedExisting = existing.toMutableList()
        val merged = mutableListOf<TrackedOverlayItem>()

        for ((index, det) in incoming.withIndex()) {
            var bestIdx = -1
            var bestScore = -1f

            for (i in unmatchedExisting.indices) {
                val candidate = unmatchedExisting[i]
                if (!candidate.label.equals(det.label, ignoreCase = true)) continue
                val overlap = bboxIou(candidate.smoothedBbox, det.bboxNormalized)
                val centerDist = centerDistance(candidate.smoothedBbox, det.bboxNormalized)
                val score = if (overlap > 0.05f) overlap + 1f else (1f - centerDist).coerceAtLeast(0f)
                if (score > bestScore && (overlap > 0.05f || centerDist < 0.35f)) {
                    bestScore = score
                    bestIdx = i
                }
            }

            if (bestIdx >= 0) {
                val prev = unmatchedExisting.removeAt(bestIdx)
                val smoothed = NormalizedBbox(
                    x1 = lerp(prev.smoothedBbox.x1, det.bboxNormalized.x1, alpha),
                    y1 = lerp(prev.smoothedBbox.y1, det.bboxNormalized.y1, alpha),
                    x2 = lerp(prev.smoothedBbox.x2, det.bboxNormalized.x2, alpha),
                    y2 = lerp(prev.smoothedBbox.y2, det.bboxNormalized.y2, alpha),
                )
                merged.add(
                    TrackedOverlayItem(
                        id = prev.id,
                        label = det.label,
                        confidence = det.confidence,
                        smoothedBbox = smoothed,
                        condition = det.condition,
                        availableConditions = det.availableConditions,
                        recommendation = det.recommendation,
                        lastSeenMs = nowMs,
                    ),
                )
            } else {
                merged.add(
                    TrackedOverlayItem(
                        id = "${det.label}_${nowMs}_$index",
                        label = det.label,
                        confidence = det.confidence,
                        smoothedBbox = det.bboxNormalized,
                        condition = det.condition,
                        availableConditions = det.availableConditions,
                        recommendation = det.recommendation,
                        lastSeenMs = nowMs,
                    ),
                )
            }
        }

        // Briefly retain recently seen items so 1-frame drops do not flicker the AR popup.
        for (stale in unmatchedExisting) {
            if (nowMs - stale.lastSeenMs <= holdMs) {
                merged.add(stale)
            }
        }

        return merged
    }

    private fun lerp(a: Float, b: Float, alpha: Float): Float = a + (b - a) * alpha

    private fun bboxIou(a: NormalizedBbox, b: NormalizedBbox): Float {
        val ix1 = max(a.x1, b.x1)
        val iy1 = max(a.y1, b.y1)
        val ix2 = min(a.x2, b.x2)
        val iy2 = min(a.y2, b.y2)
        val iw = (ix2 - ix1).coerceAtLeast(0f)
        val ih = (iy2 - iy1).coerceAtLeast(0f)
        val inter = iw * ih
        if (inter <= 0f) return 0f
        val areaA = (a.x2 - a.x1).coerceAtLeast(0f) * (a.y2 - a.y1).coerceAtLeast(0f)
        val areaB = (b.x2 - b.x1).coerceAtLeast(0f) * (b.y2 - b.y1).coerceAtLeast(0f)
        val union = areaA + areaB - inter
        return if (union <= 0f) 0f else inter / union
    }

    private fun centerDistance(a: NormalizedBbox, b: NormalizedBbox): Float {
        val ax = (a.x1 + a.x2) / 2f
        val ay = (a.y1 + a.y2) / 2f
        val bx = (b.x1 + b.x2) / 2f
        val by = (b.y1 + b.y2) / 2f
        val dx = ax - bx
        val dy = ay - by
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }
}
