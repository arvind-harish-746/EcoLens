package com.ecolens.ar

data class NormalizedBbox(
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
)

data class ScreenRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    val centerX: Float get() = (left + right) / 2f
}

data class Recommendation(
    val category: String,
    val action: String,
    val binType: String,
    val instruction: String,
    val warning: String?,
)

data class DetectionItem(
    val label: String,
    val confidence: Float,
    val bboxNormalized: NormalizedBbox,
    val condition: String?,
    val availableConditions: List<String>,
    val recommendation: Recommendation,
)

data class AnalyzeResponse(
    val success: Boolean,
    val location: String,
    val imageWidth: Int,
    val imageHeight: Int,
    val results: List<DetectionItem>,
    val latencyMs: Long,
)

data class TrackedOverlayItem(
    val id: String,
    val label: String,
    val confidence: Float,
    val smoothedBbox: NormalizedBbox,
    val condition: String?,
    val availableConditions: List<String>,
    val recommendation: Recommendation,
    val lastSeenMs: Long,
)

enum class ConnectionStatus {
    IDLE,
    CONNECTED,
    ERROR,
}

object ServerUrlNormalizer {
    const val DEFAULT_PORT = 5001
    const val DEFAULT_URL = "http://192.168.43.1:5001"

    fun normalize(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) return DEFAULT_URL

        val withScheme = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else {
            "http://$trimmed"
        }

        val schemeEnd = withScheme.indexOf("://") + 3
        val hostPort = withScheme.substring(schemeEnd).substringBefore('/')
        val hasPort = hostPort.contains(':')
        return if (hasPort) {
            withScheme.substring(0, schemeEnd) + hostPort
        } else {
            "${withScheme.substring(0, schemeEnd)}$hostPort:$DEFAULT_PORT"
        }
    }
}
