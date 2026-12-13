package com.wangzan101.mika.cap.phone.display

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.display.DisplayManager
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.shell.IMikaShell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

/**
 * 直接使用设备主屏幕（[Display.DEFAULT_DISPLAY]）的展示端口。
 *
 * 与虚拟屏 [AgentDisplay]（由 ImageReader 持续推帧）不同，主屏幕为按需拉帧：
 * - [refreshFrame] 优先走无障碍截图，遇到限频/失败或异常黑帧时自动回退到内置助手 `screencap -p`（仍遵守 FLAG_SECURE）；
 * - 内部持有独立原图 [fullFrame] 与缩略预览帧 [_frames]，[latestFrameBitmap] 始终返回独立副本，
 *   调用方（PNG 编码、OCR）回收副本时不会破坏缓存或预览帧；
 * - 维护单调时间戳 [frameTimestampNanos] 与过期标记 [stale]，确保启动 App / 执行动作后
 *   [com.wangzan101.mika.cap.phone.a11y.FrameFreshness] 不会死锁在旧时间戳上。
 */
class MainAgentDisplay(
    private val captureA11y: suspend () -> ScreenAccessibility.MainShot,
    private val captureShellPng: suspend () -> ByteArray?,
    private val displaySize: () -> Pair<Int, Int>,
    private val monoNanos: () -> Long = System::nanoTime,
    private val uptimeMs: () -> Long = SystemClock::uptimeMillis,
) : AgentDisplayPort {

    constructor(
        a11y: ScreenAccessibility,
        shell: IMikaShell,
        displayManager: DisplayManager,
        fallbackWidth: Int,
        fallbackHeight: Int,
    ) : this(
        captureA11y = { a11y.takeMainScreenshot() },
        captureShellPng = { captureViaShell(shell) },
        displaySize = { readMainDisplaySize(displayManager, fallbackWidth, fallbackHeight) },
    )

    override val displayId: Int get() = Display.DEFAULT_DISPLAY

    override val width: Int get() = currentSize().first
    override val height: Int get() = currentSize().second
    override val previewWidth: Int get() = _frames.value?.takeUnless { it.isRecycled }?.width ?: previewSize(width, height).first
    override val previewHeight: Int get() = _frames.value?.takeUnless { it.isRecycled }?.height ?: previewSize(width, height).second

    private val _frames = MutableStateFlow<Bitmap?>(null)
    override val frames: StateFlow<Bitmap?> = _frames.asStateFlow()

    private val captureMutex = Mutex()
    private val frameLock = Any()
    private var fullFrame: Bitmap? = null
    private var frameTimestampNanos = 0L
    private var lastCaptureUptimeMs = 0L
    @Volatile private var stale = true
    @Volatile private var released = false

    private fun currentSize(): Pair<Int, Int> {
        val (w, h) = displaySize()
        if (w > 0 && h > 0) return w to h
        synchronized(frameLock) {
            val bmp = fullFrame
            if (bmp != null && !bmp.isRecycled) return bmp.width to bmp.height
        }
        return 1080 to 2400
    }

    override fun invalidateFrame() {
        stale = true
    }

    override suspend fun refreshFrame(minTimestampNanos: Long, force: Boolean): Boolean {
        if (released) return false
        return captureMutex.withLock {
            if (released) return@withLock false
            val nowMs = uptimeMs()
            synchronized(frameLock) {
                val hasValid = fullFrame != null && !fullFrame!!.isRecycled
                val freshEnough = !force && !stale && hasValid &&
                    frameTimestampNanos > minTimestampNanos &&
                    (nowMs - lastCaptureUptimeMs) < FRESH_CACHE_MS
                if (freshEnough) return@withLock true
            }

            val captured = captureBestBitmap() ?: return@withLock false
            val ts = maxOf(monoNanos(), minTimestampNanos + 1L)
            val preview = buildPreview(captured)
            synchronized(frameLock) {
                if (released) {
                    captured.recycle()
                    if (preview !== captured) preview.recycle()
                    return@withLock false
                }
                val old = fullFrame
                fullFrame = captured
                frameTimestampNanos = ts
                lastCaptureUptimeMs = uptimeMs()
                stale = false
                _frames.value = preview
                old?.recycle()
            }
            true
        }
    }

    private suspend fun captureBestBitmap(): Bitmap? {
        val a11yShot = runCatching { captureA11y() }.getOrElse {
            Log.w(TAG, "takeMainScreenshot threw", it)
            ScreenAccessibility.MainShot.Failed(-1)
        }
        return when (a11yShot) {
            ScreenAccessibility.MainShot.Secure -> {
                // 尊重 FLAG_SECURE：不绕过安全窗口，清除缓存帧以免返回旧画面
                clearCachedFrame()
                null
            }
            is ScreenAccessibility.MainShot.Ok -> {
                val bmp = a11yShot.bitmap
                val black = runCatching { FrameMath.isBlack(bmp.width, bmp.height, bmp::getPixel) }.getOrDefault(false)
                if (!black) {
                    bmp
                } else {
                    // 部分 ROM 的无障碍截屏在过渡或合成异常时会返回全黑帧；尝试用 shell screencap 复核
                    // （screencap 同样遵守 FLAG_SECURE，安全窗口仍会是黑帧）
                    val fallback = decodeShellFallback()
                    if (fallback != null && !runCatching { FrameMath.isBlack(fallback.width, fallback.height, fallback::getPixel) }.getOrDefault(true)) {
                        bmp.recycle()
                        fallback
                    } else {
                        fallback?.recycle()
                        bmp
                    }
                }
            }
            is ScreenAccessibility.MainShot.Failed -> {
                Log.w(TAG, "a11y screenshot failed (code=${a11yShot.code}), falling back to shell capture")
                decodeShellFallback()
            }
        }
    }

    private suspend fun decodeShellFallback(): Bitmap? {
        val png = runCatching { captureShellPng() }.getOrNull() ?: return null
        if (png.isEmpty()) return null
        return runCatching {
            val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
            val decoded = BitmapFactory.decodeByteArray(png, 0, png.size, opts) ?: return@runCatching null
            if (decoded.config == Bitmap.Config.ARGB_8888) decoded
            else decoded.copy(Bitmap.Config.ARGB_8888, false).also { decoded.recycle() }
        }.onFailure { Log.w(TAG, "shell capture decode failed", it) }.getOrNull()
    }

    private fun clearCachedFrame() {
        synchronized(frameLock) {
            fullFrame?.recycle()
            fullFrame = null
            _frames.value = null
            stale = true
        }
    }

    override fun latestFrameBitmap(): Bitmap? = synchronized(frameLock) {
        val bmp = fullFrame
        if (released || bmp == null || bmp.isRecycled) null
        else runCatching { bmp.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
    }

    override fun latestFramePng(): ByteArray? {
        val copy = latestFrameBitmap() ?: return null
        return try {
            ByteArrayOutputStream().also { copy.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        } finally {
            copy.recycle()
        }
    }

    override fun lastFrameAt(): Long? = synchronized(frameLock) {
        frameTimestampNanos.takeIf { !released && it > 0L }
    }

    override fun release() {
        if (released) return
        released = true
        synchronized(frameLock) {
            fullFrame?.recycle()
            fullFrame = null
            _frames.value = null
            frameTimestampNanos = 0L
        }
    }

    private fun buildPreview(source: Bitmap): Bitmap {
        val (pw, ph) = previewSize(source.width, source.height)
        return if (pw == source.width && ph == source.height) {
            source.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            Bitmap.createScaledBitmap(source, pw, ph, true)
        }
    }

    companion object {
        private const val TAG = "MainAgentDisplay"
        private const val PREVIEW_SHORT_SIDE = 360
        /** 无动作干扰时的短缓存窗口：同一步内连续 frameGrid / screenshotPng / OCR 复用同一帧，避免触发安卓 1s 截屏限频。 */
        internal const val FRESH_CACHE_MS = 350L

        internal fun previewSize(w: Int, h: Int): Pair<Int, Int> {
            val short = minOf(w, h)
            if (short <= 0 || short <= PREVIEW_SHORT_SIDE) return maxOf(1, w) to maxOf(1, h)
            val scale = PREVIEW_SHORT_SIDE.toFloat() / short
            return maxOf(1, (w * scale).roundToInt()) to maxOf(1, (h * scale).roundToInt())
        }

        private fun readMainDisplaySize(displayManager: DisplayManager, fallbackW: Int, fallbackH: Int): Pair<Int, Int> {
            val d = displayManager.getDisplay(Display.DEFAULT_DISPLAY) ?: return fallbackW to fallbackH
            val m = DisplayMetrics()
            @Suppress("DEPRECATION")
            d.getRealMetrics(m)
            return if (m.widthPixels > 0 && m.heightPixels > 0) m.widthPixels to m.heightPixels else fallbackW to fallbackH
        }

        private suspend fun captureViaShell(shell: IMikaShell): ByteArray? = withContext(Dispatchers.IO) {
            val pfd = runCatching { shell.captureMainScreen() }.getOrNull() ?: return@withContext null
            try {
                ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() }
            } catch (t: Throwable) {
                Log.w(TAG, "reading shell capture pipe failed", t)
                null
            }
        }
    }
}
