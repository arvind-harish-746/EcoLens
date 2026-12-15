package com.ecolens.ar

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class EcoLensApiClient {
    private val client = OkHttpClient.Builder()
        .connectTimeout(2500, TimeUnit.MILLISECONDS)
        .writeTimeout(4000, TimeUnit.MILLISECONDS)
        .readTimeout(4000, TimeUnit.MILLISECONDS)
        .build()

    suspend fun checkHealth(baseUrl: String): Result<Long> = withContext(Dispatchers.IO) {
        val normalized = ServerUrlNormalizer.normalize(baseUrl)
        val startNs = System.nanoTime()
        val request = Request.Builder()
            .url("$normalized/health")
            .get()
            .build()

        try {
            client.newCall(request).execute().use { response ->
                val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                val bodyStr = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext Result.failure(
                        IOException("HTTP ${response.code}: $bodyStr"),
                    )
                }
                val json = JSONObject(bodyStr)
                if (json.optString("status") == "ok") {
                    Result.success(elapsedMs)
                } else {
                    Result.failure(IOException("Unexpected /health payload: $bodyStr"))
                }
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun analyzeFrame(
        baseUrl: String,
        jpegBytes: ByteArray,
        condition: String?,
        location: String,
    ): Result<AnalyzeResponse> = withContext(Dispatchers.IO) {
        val normalized = ServerUrlNormalizer.normalize(baseUrl)
        val startNs = System.nanoTime()

        val bodyBuilder = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(
                "image",
                "frame.jpg",
                jpegBytes.toRequestBody("image/jpeg".toMediaType()),
            )
            .addFormDataPart("location", location.ifBlank { "bengaluru" })

        if (!condition.isNullOrBlank()) {
            bodyBuilder.addFormDataPart("condition", condition.trim())
        }

        val request = Request.Builder()
            .url("$normalized/api/analyze")
            .post(bodyBuilder.build())
            .build()

        try {
            client.newCall(request).execute().use { response ->
                val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                val bodyStr = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext Result.failure(
                        IOException("HTTP ${response.code}: $bodyStr"),
                    )
                }
                Result.success(parseAnalyzeResponse(bodyStr, elapsedMs))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    companion object {
        fun parseAnalyzeResponse(rawJson: String, latencyMs: Long = 0L): AnalyzeResponse {
            val root = JSONObject(rawJson)
            val success = root.optBoolean("success", false)
            if (!success) {
                throw IOException(root.optString("error", "Analyze request failed"))
            }

            val location = root.optString("location", "bengaluru")
            val sizeObj = root.optJSONObject("image_size")
            val imgWidth = sizeObj?.optInt("width", 0) ?: 0
            val imgHeight = sizeObj?.optInt("height", 0) ?: 0

            val resultsArray = root.optJSONArray("results")
            val items = buildList {
                if (resultsArray != null) {
                    for (i in 0 until resultsArray.length()) {
                        val entry = resultsArray.getJSONObject(i)
                        val obj = entry.getJSONObject("object")
                        val normArray = obj.getJSONArray("bbox_normalized")
                        val bboxNorm = NormalizedBbox(
                            x1 = normArray.getDouble(0).toFloat(),
                            y1 = normArray.getDouble(1).toFloat(),
                            x2 = normArray.getDouble(2).toFloat(),
                            y2 = normArray.getDouble(3).toFloat(),
                        )

                        val condJson = entry.opt("condition")
                        val condition = if (condJson == null || condJson == JSONObject.NULL) {
                            null
                        } else {
                            condJson.toString()
                        }

                        val availArr = entry.optJSONArray("available_conditions")
                        val availableConditions = buildList {
                            if (availArr != null) {
                                for (j in 0 until availArr.length()) {
                                    add(availArr.getString(j))
                                }
                            }
                        }

                        val recObj = entry.getJSONObject("recommendation")
                        val warnJson = recObj.opt("warning")
                        val warning = if (warnJson == null || warnJson == JSONObject.NULL) {
                            null
                        } else {
                            warnJson.toString()
                        }

                        val recommendation = Recommendation(
                            category = recObj.optString("category", "unknown"),
                            action = recObj.optString("action", "manual_check"),
                            binType = recObj.optString("bin_type", "unknown"),
                            instruction = recObj.optString("instruction", ""),
                            warning = warning,
                        )

                        add(
                            DetectionItem(
                                label = obj.getString("label"),
                                confidence = obj.getDouble("confidence").toFloat(),
                                bboxNormalized = bboxNorm,
                                condition = condition,
                                availableConditions = availableConditions,
                                recommendation = recommendation,
                            ),
                        )
                    }
                }
            }

            return AnalyzeResponse(
                success = true,
                location = location,
                imageWidth = imgWidth,
                imageHeight = imgHeight,
                results = items,
                latencyMs = latencyMs,
            )
        }
    }
}
