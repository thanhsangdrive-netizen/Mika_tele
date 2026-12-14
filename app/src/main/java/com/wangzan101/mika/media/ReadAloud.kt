package com.wangzan101.mika.media

import android.content.Context
import com.wangzan101.mika.core.model.TtsCapabilities
import com.wangzan101.mika.core.model.TtsModel
import com.wangzan101.mika.core.model.TtsRequest
import com.wangzan101.mika.settings.VoiceChoice
import com.wangzan101.mika.settings.VoiceSettings
import com.wangzan101.mika.voice.model.TtsSelectionController
import com.wangzan101.mika.voice.model.settingsProtocol

/** Check the current master switch before resolving a provider or synthesizing speech. */
internal suspend fun readAloud(
    text: String,
    settings: VoiceSettings,
    model: (VoiceChoice, TtsCapabilities) -> TtsModel?,
    play: suspend (TtsModel, List<TtsRequest>, Boolean) -> Unit,
) {
    val state = settings.state.value
    if (!state.enabled) return
    val choice = state.choice ?: return
    if (text.isBlank()) return
    val caps = settings.capabilities() ?: return
    val tts = model(choice, caps) ?: return
    play(tts, speechRequests(text, choice.voice, choice.speed), streamable(choice.speed))
}

/**
 * 迁移后的朗读入口:模型从目录解析、经同一控制器/注册表创建,音色、语速留在 [settings]。
 * 不限字数:整条回答按句子分段,一段一段读完。模型能流式、语速是 1.0 时边合成边读,不能时播放器退回整段合成。
 * 未选模型、关闭总开关或文本为空时静默跳过;解析失败抛给调用方显示。
 */
internal suspend fun readAloudMigrated(
    text: String,
    settings: VoiceSettings,
    context: Context,
    tts: TtsSelectionController,
    play: suspend (TtsModel, List<TtsRequest>, Boolean) -> Unit,
) {
    val state = settings.state.value
    if (!state.enabled) return
    val ref = tts.current() ?: return
    val protocol = tts.requireModel(ref).model.tts?.protocol?.settingsProtocol() ?: return
    val caps = settings.capabilities(protocol)
    if (text.isBlank()) return
    val model = tts.createSpeaker(context, ref, caps)
    play(model, speechRequests(text, state.voice, state.speed), streamable(state.speed))
}

/** 流式只在原速时用(边合成边读的接口不带语速);模型本身能不能流式由播放器判断。 */
internal fun streamable(speed: Float): Boolean = speed == 1f

/**
 * 每段都在服务商单次请求的长度以内,所以回答多长都能读完;第一段短,开口快。
 * 所有模型都分段:不能流式的模型由播放器在播这一段时先合成下一段。
 */
private fun speechRequests(text: String, voice: String, speed: Float): List<TtsRequest> =
    splitForSpeech(text).map { segment -> TtsRequest(segment, voice.ifBlank { null }, speed, "wav") }

private val GRAPHEME = Regex("\\X")
private val PARAGRAPH_BREAK = Regex("(?:\\r?\\n[ \t]*){2,}")

// Budget for roughly 76 CJK characters or 228 Latin letters, with room for pauses.
private const val SPEECH_CHUNK_BUDGET = 228
private const val MIN_PARAGRAPH_WEIGHT = SPEECH_CHUNK_BUDGET * 2 / 3
private val CJK_SCRIPTS = setOf(
    Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA,
    Character.UnicodeScript.HANGUL, Character.UnicodeScript.BOPOMOFO,
)

private fun speechWeight(grapheme: String): Int {
    val codePoint = grapheme.codePointAt(0)
    val block = Character.UnicodeBlock.of(codePoint)
    val wide = Character.UnicodeScript.of(codePoint) in CJK_SCRIPTS ||
        block == Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION ||
        block == Character.UnicodeBlock.HALFWIDTH_AND_FULLWIDTH_FORMS
    return if (wide) 3 else 1
}

/** Prefer complete sentences and list lines when a request would be too long. */
private fun splitForSpeech(text: String): List<String> {
    val graphemes = GRAPHEME.findAll(text).toList()
    val weights = graphemes.map { speechWeight(it.value) }
    if (weights.sum() <= SPEECH_CHUNK_BUDGET) return listOf(text)
    val paragraphEnds = PARAGRAPH_BREAK.findAll(text).map { it.range.last }.toSet()
    val parts = mutableListOf<String>()
    var start = 0
    while (start < graphemes.size) {
        var end = start
        var weight = 0
        var paragraphEnd = 0
        var sentenceEnd = 0
        var hasSpeech = false
        var clauseEnd = 0
        var wordEnd = 0
        while (end < graphemes.size) {
            val grapheme = graphemes[end].value
            weight += weights[end]
            if (weight > SPEECH_CHUNK_BUDGET) break
            hasSpeech = hasSpeech || grapheme.isNotBlank()
            end++
            if (hasSpeech && weight >= MIN_PARAGRAPH_WEIGHT && graphemes[end - 1].range.last in paragraphEnds) {
                paragraphEnd = end
            }
            // A boundary far from the budget can leave most of the request unused.
            if (weight < SPEECH_CHUNK_BUDGET / 2) continue
            when {
                grapheme.contains('\n') || grapheme.contains('\r') -> sentenceEnd = end
                grapheme in "。！？!?…" -> sentenceEnd = end
                grapheme == "." && graphemes.getOrNull(end)?.value?.isBlank() == true -> sentenceEnd = end
                grapheme in "，、；：,;:" -> clauseEnd = end
                grapheme.isBlank() -> wordEnd = end
            }
        }
        val boundary = when {
            // Keep a short closing paragraph in the same request when it fits.
            end == graphemes.size -> end
            paragraphEnd != 0 -> paragraphEnd
            sentenceEnd > start -> sentenceEnd
            clauseEnd > start -> clauseEnd
            wordEnd > start -> wordEnd
            else -> end
        }
        val part = text.substring(graphemes[start].range.first, graphemes[boundary - 1].range.last + 1)
        if (part.isNotBlank()) parts += part
        start = boundary
    }
    return parts
}
