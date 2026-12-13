package com.wangzan101.mika.cap.phone.display

import android.graphics.Bitmap
import android.view.Display
import kotlinx.coroutines.flow.StateFlow

/**
 * 抽象展示端口：支持背景虚拟屏（[AgentDisplay]）或设备主屏幕（[MainAgentDisplay]）。
 */
interface AgentDisplayPort {
    val displayId: Int
    val width: Int
    val height: Int
    val previewWidth: Int
    val previewHeight: Int
    val frames: StateFlow<Bitmap?>
    val isMainDisplay: Boolean get() = displayId == Display.DEFAULT_DISPLAY

    fun latestFramePng(): ByteArray?
    fun lastFrameAt(): Long?
    fun latestFrameBitmap(): Bitmap?

    /**
     * 按需拉取一帧新画面（主屏模式使用；虚拟屏由 ImageReader 自动推送，默认返回 false）。
     * [minTimestampNanos] > 0 时要求帧时间戳严格晚于该值；[force] 为 true 时跳过短缓存强制重截。
     */
    suspend fun refreshFrame(minTimestampNanos: Long = 0L, force: Boolean = false): Boolean = false

    /** 动作改变了界面时标记当前缓存帧已过期，下次截图/OCR 时强制采集新帧。 */
    fun invalidateFrame() {}

    fun setInteractiveQuality(interactive: Boolean) {}
    suspend fun resize(newWidth: Int, newHeight: Int, newDpi: Int): Boolean = false
    fun release()
}
