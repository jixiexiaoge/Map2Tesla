package com.navipilot.amap2tesla.video

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.graphics.Rect
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean

class MjpegEncoder(
    private val width: Int,
    private val height: Int,
    private val frameStore: LatestFrameStore,
    fps: Int = 15,
    quality: Int = 86,
    private val onFirstFramePublished: ((Int) -> Unit)? = null,
    private val onEncodingError: ((String) -> Unit)? = null,
) : AutoCloseable {
    @Volatile
    private var currentQuality = quality.coerceIn(1, 100)
    private val thread = HandlerThread("Amap2Tesla-mjpeg").apply { start() }
    private val handler = Handler(thread.looper)
    private val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
    private val output = ByteArrayOutputStream(512 * 1024)
    private var paddedBitmap: Bitmap? = null
    private var croppedBitmap: Bitmap? = null
    private var cropCanvas: Canvas? = null
    private val cropRect = Rect(0, 0, width, height)
    private val framePacer = FramePacer(fps)
    private var lastEncodingErrorAt = 0L
    private val firstFramePublished = AtomicBoolean(false)
    @Volatile
    private var closed = false

    val surface: Surface
        get() = reader.surface

    init {
        reader.setOnImageAvailableListener({ source ->
            if (closed) return@setOnImageAvailableListener
            val image = try {
                source.acquireLatestImage()
            } catch (error: IllegalStateException) {
                if (!closed) Log.e(TAG, "Cannot acquire projection image", error)
                null
            } ?: return@setOnImageAvailableListener
            try {
                if (!framePacer.shouldEncode(System.nanoTime())) return@setOnImageAvailableListener

                val plane = image.planes.firstOrNull() ?: return@setOnImageAvailableListener
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                if (pixelStride <= 0 || rowStride < width * pixelStride) {
                    Log.e(TAG, "Invalid image stride: pixel=$pixelStride row=$rowStride")
                    return@setOnImageAvailableListener
                }
                val paddedWidth = rowStride / pixelStride
                ensureBitmaps(paddedWidth)

                plane.buffer.rewind()
                paddedBitmap!!.copyPixelsFromBuffer(plane.buffer)
                val bitmap = if (paddedWidth == width) {
                    paddedBitmap!!
                } else {
                    cropCanvas!!.drawBitmap(paddedBitmap!!, cropRect, cropRect, null)
                    croppedBitmap!!
                }
                if (closed) return@setOnImageAvailableListener

                output.reset()
                if (bitmap.compress(Bitmap.CompressFormat.JPEG, currentQuality, output)) {
                    val jpeg = output.toByteArray()
                    synchronized(this) {
                        if (!closed) frameStore.publish(jpeg)
                    }
                    if (firstFramePublished.compareAndSet(false, true)) {
                        Log.i(TAG, "First JPEG frame published size=${jpeg.size}")
                        onFirstFramePublished?.invoke(jpeg.size)
                    }
                } else {
                    Log.e(TAG, "Projection JPEG compression failed")
                }
            } catch (error: Exception) {
                Log.e(TAG, "Failed to encode projection frame", error)
                val errorAt = android.os.SystemClock.elapsedRealtime()
                if (errorAt - lastEncodingErrorAt >= ERROR_REPORT_INTERVAL_MS) {
                    lastEncodingErrorAt = errorAt
                    onEncodingError?.invoke(
                        "投屏视频转 JPEG 失败：${error.message ?: error.javaClass.simpleName}",
                    )
                }
            } finally {
                image.close()
            }
        }, handler)
    }

    private fun ensureBitmaps(paddedWidth: Int) {
        if (paddedBitmap?.width != paddedWidth || paddedBitmap?.height != height) {
            paddedBitmap?.recycle()
            paddedBitmap = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
        }
        if (paddedWidth != width &&
            (croppedBitmap?.width != width || croppedBitmap?.height != height)
        ) {
            croppedBitmap?.recycle()
            croppedBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            cropCanvas = Canvas(croppedBitmap!!)
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        reader.setOnImageAvailableListener(null, null)
        if (!handler.post { releaseResources(); thread.quitSafely() }) {
            releaseResources()
            thread.quitSafely()
        }
    }

    private fun releaseResources() {
        reader.close()
        paddedBitmap?.recycle()
        croppedBitmap?.recycle()
        paddedBitmap = null
        croppedBitmap = null
        cropCanvas = null
    }

    private companion object {
        const val TAG = "MjpegEncoder"
        const val ERROR_REPORT_INTERVAL_MS = 5_000L
    }
}

internal class FramePacer(fps: Int) {
    @Volatile
    private var intervalNanos = intervalFor(fps)
    @Volatile
    private var toleranceNanos = minOf(2_000_000L, intervalNanos / 10)
    private var nextFrameAtNanos: Long? = null

    @Synchronized
    fun shouldEncode(nowNanos: Long): Boolean {
        val deadline = nextFrameAtNanos
        if (deadline != null && nowNanos + toleranceNanos < deadline) return false
        nextFrameAtNanos = if (deadline == null) nowNanos + intervalNanos else {
            deadline + ((nowNanos - deadline).coerceAtLeast(0) / intervalNanos + 1) * intervalNanos
        }
        return true
    }

    companion object {
        private fun intervalFor(fps: Int): Long =
            1_000_000_000L / fps.also { require(it > 0) { "FPS must be positive" } }
    }
}
