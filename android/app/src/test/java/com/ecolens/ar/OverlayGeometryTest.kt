package com.ecolens.ar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayGeometryTest {

    @Test
    fun normalizeServerUrlHandlesBareIpAndPort() {
        assertEquals("http://192.168.43.10:5001", ServerUrlNormalizer.normalize("192.168.43.10"))
        assertEquals("http://192.168.43.10:8080", ServerUrlNormalizer.normalize("192.168.43.10:8080/"))
        assertEquals("http://172.20.10.2:5001", ServerUrlNormalizer.normalize("http://172.20.10.2:5001/"))
    }

    @Test
    fun parseAnalyzeResponseExtractsFields() {
        val sample = """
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
        """.trimIndent()

        val parsed = EcoLensApiClient.parseAnalyzeResponse(sample, latencyMs = 35L)
        assertTrue(parsed.success)
        assertEquals("bengaluru", parsed.location)
        assertEquals(1200, parsed.imageWidth)
        assertEquals(896, parsed.imageHeight)
        assertEquals(1, parsed.results.size)
        val item = parsed.results.first()
        assertEquals("bottle", item.label)
        assertEquals("blue_dry", item.recommendation.binType)
        assertEquals(listOf("empty", "contaminated"), item.availableConditions)
        assertEquals(null, item.recommendation.warning)
    }

    @Test
    fun fillCenterMappingCropsHorizontalOverflowForPortraitPreview() {
        // 4:3 portrait frame (480x640) shown inside 1080x2400 screen -> horizontal center-crop
        val rect = OverlayGeometry.mapNormalizedBboxToScreen(
            bbox = NormalizedBbox(0.5f, 0.25f, 0.75f, 0.75f),
            imageWidth = 480,
            imageHeight = 640,
            viewWidth = 1080f,
            viewHeight = 2400f,
        )
        // scale = 2400 / 640 = 3.75; scaledImgW = 1800 -> dx = (1080 - 1800) / 2 = -360
        // left = 0.5 * 1800 - 360 = 540, top = 0.25 * 2400 = 600
        assertEquals(540f, rect.left, 0.5f)
        assertEquals(600f, rect.top, 0.5f)
        assertEquals(990f, rect.right, 0.5f)
        assertEquals(1800f, rect.bottom, 0.5f)
    }

    @Test
    fun smoothAndMergeHoldsTransientDropAndSmoothsCoordinates() {
        val rec = Recommendation("dry_waste", "recycle", "blue_dry", "Recycle it", null)
        val first = OverlayGeometry.smoothAndMergeDetections(
            existing = emptyList(),
            incoming = listOf(
                DetectionItem(
                    label = "bottle",
                    confidence = 0.9f,
                    bboxNormalized = NormalizedBbox(0.2f, 0.2f, 0.4f, 0.6f),
                    condition = "unknown",
                    availableConditions = listOf("empty"),
                    recommendation = rec,
                ),
            ),
            nowMs = 1000L,
        )
        assertEquals(1, first.size)

        // Smooth update
        val second = OverlayGeometry.smoothAndMergeDetections(
            existing = first,
            incoming = listOf(
                DetectionItem(
                    label = "bottle",
                    confidence = 0.92f,
                    bboxNormalized = NormalizedBbox(0.3f, 0.2f, 0.5f, 0.6f),
                    condition = "unknown",
                    availableConditions = listOf("empty"),
                    recommendation = rec,
                ),
            ),
            nowMs = 1200L,
            alpha = 0.5f,
        )
        assertEquals(1, second.size)
        assertEquals(first[0].id, second[0].id)
        assertEquals(0.25f, second[0].smoothedBbox.x1, 0.001f)

        // Held during 1 dropped frame within 550ms
        val held = OverlayGeometry.smoothAndMergeDetections(
            existing = second,
            incoming = emptyList(),
            nowMs = 1500L,
            holdMs = 550L,
        )
        assertEquals(1, held.size)

        // Expired after holdMs
        val expired = OverlayGeometry.smoothAndMergeDetections(
            existing = held,
            incoming = emptyList(),
            nowMs = 1900L,
            holdMs = 550L,
        )
        assertTrue(expired.isEmpty())
    }
}
