package com.ecolens.ar

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.camera.core.ImageProxy
import java.io.ByteArrayOutputStream
import kotlin.math.max

data class EncodedFrame(
    val jpegBytes: ByteArray,
    val width: Int,
    val height: Int,
)

object CameraFrameEncoder {
    private const val MAX_LONGEST_EDGE = 720

    /**
     * Converts a CameraX [ImageProxy] into an upright, resized JPEG payload so the server's
     * normalized bounding boxes map directly onto the portrait `PreviewView`.
     */
    fun encodeUprightJpeg(imageProxy: ImageProxy, quality: Int = 78): EncodedFrame {
        val rawBitmap = imageProxy.toBitmap()
        val rotationDegrees = imageProxy.imageInfo.rotationDegrees.toFloat()

        val longestEdge = max(rawBitmap.width, rawBitmap.height)
        val scale = if (longestEdge > MAX_LONGEST_EDGE) {
            MAX_LONGEST_EDGE.toFloat() / longestEdge.toFloat()
        } else {
            1f
        }

        val matrix = Matrix().apply {
            if (rotationDegrees != 0f) {
                postRotate(rotationDegrees)
            }
            if (scale < 1f) {
                postScale(scale, scale)
            }
        }

        val upright = if (rotationDegrees != 0f || scale < 1f) {
            Bitmap.createBitmap(rawBitmap, 0, 0, rawBitmap.width, rawBitmap.height, matrix, true)
        } else {
            rawBitmap
        }

        val stream = ByteArrayOutputStream(64 * 1024)
        upright.compress(Bitmap.CompressFormat.JPEG, quality, stream)
        val width = upright.width
        val height = upright.height

        if (upright !== rawBitmap) {
            rawBitmap.recycle()
        }
        upright.recycle()

        return EncodedFrame(
            jpegBytes = stream.toByteArray(),
            width = width,
            height = height,
        )
    }
}
