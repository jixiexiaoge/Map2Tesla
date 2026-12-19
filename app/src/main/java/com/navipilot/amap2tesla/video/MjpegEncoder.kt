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
import java.nio.ByteBuffer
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
    @Volatile
    var paused: Boolean = false
    private val thread = HandlerThread("Amap2Tesla-mjpeg").apply { start() }
    private val handler = Handler(thread.looper)
    private val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
    private val output = ByteArrayOutputStream(512 * 1024)
    private var paddedBitmap: Bitmap? = null
    private var croppedBitmap: Bitmap? = null
    private var cropCanvas: Canvas? = null
    private val cropRect = Rect(0, 0, width, height)
    private val framePacer = FramePacer(fps)
    private val adaptiveController = AdaptiveFrameController(idleFps = IDLE_FPS)
    private val qualityController = QualityController(
        baseFps = fps,
        baseQuality = quality.coerceIn(1, 100),
    )
    @Volatile
    private var blackSinceMillis: Long = 0L
    private var lastEncodingErrorAt = 0L
    private val firstFramePublished = AtomicBoolean(false)
    @Volatile
    private var closed = false

    val surface: Surface
        get() = reader.surface

    fun notifyActivity() {
        adaptiveController.notifyActivity()
    }

    fun reportCongestion() {
        val level = qualityController.onCongestion(android.os.SystemClock.elapsedRealtime()) ?: return
        applyQualityLevel(level)
    }

    fun tickQuality() {
        val level = qualityController.tick(android.os.SystemClock.elapsedRealtime()) ?: return
        applyQualityLevel(level)
    }

    fun blackScreenDurationMillis(nowMillis: Long = android.os.SystemClock.elapsedRealtime()): Long {
        val since = blackSinceMillis
        return if (since > 0L) (nowMillis - since).coerceAtLeast(0L) else 0L
    }

    private fun applyQualityLevel(level: QualityController.Level) {
        currentQuality = level.jpegQuality
        framePacer.updateFps(level.fps)
        Log.i(TAG, "Adjusted stream quality -> fps=${level.fps}, jpegQuality=${level.jpegQuality}")
    }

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
                if (paused) return@setOnImageAvailableListener
                val nowNanos = System.nanoTime()
                if (!framePacer.shouldEncode(nowNanos)) return@setOnImageAvailableListener

                val plane = image.planes.firstOrNull() ?: return@setOnImageAvailableListener
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                if (pixelStride <= 0 || rowStride < width * pixelStride) {
                    Log.e(TAG, "Invalid image stride: pixel=$pixelStride row=$rowStride")
                    return@setOnImageAvailableListener
                }
                val sample = computeSparseSample(
                    buffer = plane.buffer,
                    width = width,
                    height = height,
                    pixelStride = pixelStride,
                    rowStride = rowStride,
                )
                val nowElapsed = android.os.SystemClock.elapsedRealtime()
                if (sample.allBlack) {
                    if (blackSinceMillis == 0L) blackSinceMillis = nowElapsed
                } else {
                    blackSinceMillis = 0L
                }
                if (!adaptiveController.shouldPublish(sample.fingerprint, nowNanos)) {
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
        const val IDLE_FPS = 2
        const val SAMPLE_GRID = 16

        data class SparseSample(val fingerprint: Long, val allBlack: Boolean)

        fun computeSparseSample(
            buffer: ByteBuffer,
            width: Int,
            height: Int,
            pixelStride: Int,
            rowStride: Int,
        ): SparseSample {
            val limit = buffer.limit()
            val stepX = (width / SAMPLE_GRID).coerceAtLeast(1)
            val stepY = (height / SAMPLE_GRID).coerceAtLeast(1)
            var hash = -3750763034362895579L // FNV-1a 64-bit offset basis
            var allBlack = true
            var sampled = 0
            var y = stepY / 2
            while (y < height) {
                val rowOffset = y * rowStride
                var x = stepX / 2
                while (x < width) {
                    val idx = rowOffset + x * pixelStride
                    if (idx + 3 < limit) {
                        val r = buffer.get(idx).toInt() and 0xFF
                        val g = buffer.get(idx + 1).toInt() and 0xFF
                        val b = buffer.get(idx + 2).toInt() and 0xFF
                        if (r + g + b >= 12) allBlack = false
                        val rgb = (r shl 16) or (g shl 8) or b
                        hash = (hash xor rgb.toLong()) * 1099511628211L
                        sampled++
                    }
                    x += stepX
                }
                y += stepY
            }
            return SparseSample(fingerprint = hash, allBlack = sampled > 0 && allBlack)
        }
    }
}

/**
 * Steps stream FPS and JPEG quality down on congestion and gradually recovers after a quiet stretch.
 */
internal class QualityController(
    baseFps: Int = 15,
    baseQuality: Int = 86,
) {
    data class Level(val fps: Int, val jpegQuality: Int)

    private val levels: List<Level> = listOf(
        Level(baseFps.coerceAtLeast(6), baseQuality.coerceIn(50, 95)),
        Level((baseFps * 4 / 5).coerceAtLeast(6), (baseQuality - 12).coerceAtLeast(50)),
        Level((baseFps * 2 / 3).coerceAtLeast(6), (baseQuality - 22).coerceAtLeast(48)),
        Level((baseFps * 2 / 5).coerceAtLeast(5), (baseQuality - 30).coerceAtLeast(45)),
    )
    private var levelIndex = 0
    private var lastChangeMillis = Long.MIN_VALUE / 2
    private var lastCongestionMillis = Long.MIN_VALUE / 2

    @Synchronized
    fun current(): Level = levels[levelIndex]

    @Synchronized
    fun onCongestion(nowMillis: Long): Level? {
        lastCongestionMillis = nowMillis
        if (nowMillis - lastChangeMillis < STEP_DOWN_GAP_MS || levelIndex >= levels.lastIndex) {
            return null
        }
        levelIndex++
        lastChangeMillis = nowMillis
        return levels[levelIndex]
    }

    @Synchronized
    fun tick(nowMillis: Long): Level? {
        if (levelIndex <= 0 ||
            nowMillis - lastCongestionMillis < STEP_UP_QUIET_MS ||
            nowMillis - lastChangeMillis < STEP_UP_QUIET_MS
        ) {
            return null
        }
        levelIndex--
        lastChangeMillis = nowMillis
        return levels[levelIndex]
    }

    companion object {
        const val STEP_DOWN_GAP_MS = 1_500L
        const val STEP_UP_QUIET_MS = 8_000L
    }
}

internal class AdaptiveFrameController(
    idleFps: Int = 2,
    private val staticFramesBeforeIdle: Int = 10,
) {
    private val idleIntervalNanos: Long =
        1_000_000_000L / idleFps.also { require(it > 0) { "Idle FPS must be positive" } }
    private var lastFingerprint: Long? = null
    private var unchangedCount: Int = 0
    private var lastPublishedAtNanos: Long = 0L

    @Synchronized
    fun notifyActivity() {
        lastFingerprint = null
        unchangedCount = 0
    }

    @Synchronized
    fun shouldPublish(fingerprint: Long, nowNanos: Long): Boolean {
        val prev = lastFingerprint
        if (prev == null || prev != fingerprint) {
            lastFingerprint = fingerprint
            unchangedCount = 0
            lastPublishedAtNanos = nowNanos
            return true
        }
        unchangedCount++
        if (unchangedCount < staticFramesBeforeIdle) {
            lastPublishedAtNanos = nowNanos
            return true
        }
        if (nowNanos - lastPublishedAtNanos >= idleIntervalNanos) {
            lastPublishedAtNanos = nowNanos
            return true
        }
        return false
    }
}

internal class FramePacer(fps: Int) {
    @Volatile
    private var intervalNanos = intervalFor(fps)
    @Volatile
    private var toleranceNanos = minOf(2_000_000L, intervalNanos / 10)
    private var nextFrameAtNanos: Long? = null

    @Synchronized
    fun updateFps(fps: Int) {
        val next = intervalFor(fps)
        intervalNanos = next
        toleranceNanos = minOf(2_000_000L, next / 10)
    }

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
