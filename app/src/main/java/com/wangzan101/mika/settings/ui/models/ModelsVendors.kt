package com.wangzan101.mika.settings.ui.models

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.R
import com.wangzan101.mika.settings.Ability
import com.wangzan101.mika.settings.Provider
import com.wangzan101.mika.settings.Vendor
import com.wangzan101.mika.settings.Vendors
import com.wangzan101.mika.settings.WebSearchConfig
import com.wangzan101.mika.settings.canGenerateImages
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.PillTone
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.SearchField
import com.wangzan101.mika.ui.components.SelectChip
import com.wangzan101.mika.ui.components.StatusPill
import com.wangzan101.mika.ui.components.TileTone
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.voice.model.SttSelectionController
import com.wangzan101.mika.voice.model.VoiceAccount
import com.wangzan101.mika.voice.model.VoiceCatalogSnapshot
import com.wangzan101.mika.voice.model.VoiceVendors
import kotlinx.coroutines.flow.MutableStateFlow

private val VOICE = setOf(Ability.Listen, Ability.Speak, Ability.Realtime)

@Composable
internal fun abilityName(a: Ability): String = stringResource(
    when (a) {
        Ability.Chat -> R.string.vendor_ability_chat
        Ability.Image -> R.string.vendor_ability_image
        Ability.Video -> R.string.vendor_ability_video
        Ability.Listen -> R.string.vendor_ability_listen
        Ability.Speak -> R.string.vendor_ability_speak
        Ability.Realtime -> R.string.vendor_ability_realtime
        Ability.Search -> R.string.vendor_ability_search
    },
)

/** 「能用来：聊天 · 出图 · 听 · 说」。 */
@Composable
internal fun abilityLine(list: List<Ability>): String =
    stringResource(R.string.vendor_can, list.map { abilityName(it) }.joinToString(" · "))

/** 已添加的聊天服务商这把 Key 能用来做的事:表里和聊天同一把 Key 的那几样;认不出是哪一家的只算聊天(能出图的另算)。 */
internal fun Provider.keyAbilities(): List<Ability> = Vendors.of(this)?.let { v -> v.abilities.filter(v::sharesKey) }
    ?: listOfNotNull(Ability.Chat, Ability.Image.takeIf { canGenerateImages() })

/**
 * 从别的页(图片、视频页的「更多能做这件事的服务商」)要求打开模型页的服务商目录,并按这一样筛好。
 * 模型页出现时取走这一项。
 */
object VendorDirectoryRequest {
    /** [vendor] 不为空时直接打开这一家的填 Key 表单,否则打开目录、按 [ability] 筛好。 */
    data class Ask(val ability: Ability, val vendor: String? = null)

    val pending = MutableStateFlow<Ask?>(null)
}

/**
 * 某一用途页下面的「能做、还没接」:表里能做 [ability]、还没添加的几家,点了直接去填 Key;最后一行打开按这一样筛好的目录。
 * [added] 为已添加的服务商。
 */
@Composable
internal fun UnconnectedVendors(ability: Ability, providers: List<Provider>, onAsk: (VendorDirectoryRequest.Ask) -> Unit) {
    val missing = Vendors.offering(ability).filter { v -> v.presets.isNotEmpty() && providers.none { Vendors.of(it) == v } }
    GroupLabel(stringResource(R.string.vendor_unconnected))
    GroupCard {
        missing.forEachIndexed { i, v ->
            ListRow(null, v.name, abilityLine(v.abilities), first = i == 0,
                onClick = { onAsk(VendorDirectoryRequest.Ask(ability, v.id)) }, modifier = Modifier.testTag("unconnected-${v.id}")) { RowChevron() }
        }
        ListRow(MikaIcons.Plus, stringResource(R.string.vendor_more), first = missing.isEmpty(),
            onClick = { onAsk(VendorDirectoryRequest.Ask(ability)) }, modifier = Modifier.testTag("unconnected-more")) { RowChevron() }
    }
}

/** 已经接好的服务商:聊天服务商、单独接的语音账号、填了 Key 的搜索服务。 */
internal class AddedVendors(val providers: List<Provider>, val voice: VoiceCatalogSnapshot?, val search: WebSearchConfig?) {
    /** 单独接的语音账号(不含这台手机的、借聊天服务商 Key 的)。 */
    val voiceServices = voice?.services.orEmpty().filter {
        it.account is VoiceAccount.VoiceOwned && it.id != SttSelectionController.SYSTEM_STT_SERVICE.id
    }

    /** 填好了的搜索服务(聊天那一行已经能代表的不再单列)。 */
    val searches = search?.entries.orEmpty().filter { (p, e) ->
        (e.apiKey.isNotBlank() || (p.needsEndpoint && e.endpoint.isNotBlank())) &&
            Vendors.bySearch(p).let { v -> v == null || providers.none { Vendors.of(it) == v } }
    }.keys.toList()

    fun has(v: Vendor): Boolean = providers.any { Vendors.of(it) == v } ||
        voiceServices.any { s -> VoiceVendors.forService(s.id)?.id == v.voice && v.voice != null } ||
        (v.search != null && searches.contains(v.search))
}

/**
 * 「服务商」页:一处列出所有接好的服务商,每家写清这把 Key 能用来做什么、在给哪些用途干活。
 * 这台手机自带的听、说排最上面;聊天服务商、单独接的语音账号、填了 Key 的搜索服务依次往下;最后是「添加服务商」(打开目录)。
 */
@Composable
internal fun VendorProvidersSection(
    ui: ModelSetupUi, actions: ModelSetupActions, added: AddedVendors, openDirectory: () -> Unit,
) {
    val c = MikaTheme.colors
    GroupCard {
        ListRow(MikaIcons.Phone, stringResource(R.string.vendor_device), abilityLine(listOf(Ability.Listen, Ability.Speak)),
            first = true, onClick = actions.openVoiceCatalog, modifier = Modifier.testTag("vendor-row-device")) {
            if (actions.openVoiceCatalog != null) RowChevron()
        }
        ui.providers.forEach { p ->
            val line = if (ui.signedOut(p)) ModelsCopy.CHATGPT_SIGNED_OUT else ModelsCopy.providerLine(p, ui.listing[p.id], ui.rolesOf(p))
            val warning = ModelsCopy.UNVERIFIED.takeIf {
                ui.unverified(p).isNotEmpty() || (ui.untested(p) && ui.rolesOf(p).isNotEmpty())
            }
            ProviderRow(p, abilityLine(p.keyAbilities()) + "\n" + line, first = false, warning = warning) { actions.openProvider(p.id) }
        }
        added.voiceServices.forEach { s ->
            val vendor = VoiceVendors.forService(s.id)?.let { Vendors.byVoice(it.id) }
            val abilities = vendor?.abilities?.filter { it in VOICE } ?: listOf(Ability.Listen, Ability.Speak)
            ListRow(MikaIcons.Sound, s.name, abilityLine(abilities), onClick = actions.openVoiceCatalog,
                modifier = Modifier.testTag("vendor-row-voice-${s.id}")) { RowChevron() }
        }
        added.searches.forEach { p ->
            ListRow(MikaIcons.Search, Vendors.bySearch(p)?.name ?: p.wire, abilityLine(listOf(Ability.Search)),
                onClick = actions.openWebSearch, modifier = Modifier.testTag("vendor-row-search-${p.wire}")) { RowChevron() }
        }
        ListRow(MikaIcons.Plus, ModelsCopy.ADD_PROVIDER, titleColor = c.ink, tone = TileTone.Accent,
            onClick = openDirectory, modifier = Modifier.testTag("vendor-add"))
    }
    ProbeNote(ui, actions)
    com.wangzan101.mika.ui.components.FooterNote(ModelsCopy.KEY_NOTE)
}

/** 目录筛选:全部、聊天、出图、视频、语音(听说实时)、搜索。 */
enum class VendorFilter(val abilities: Set<Ability>) {
    All(Ability.entries.toSet()), Chat(setOf(Ability.Chat)), Image(setOf(Ability.Image)), Video(setOf(Ability.Video)),
    Voice(VOICE), Search(setOf(Ability.Search));

    companion object {
        fun of(a: Ability?): VendorFilter = when (a) {
            null -> All
            Ability.Chat -> Chat
            Ability.Image -> Image
            Ability.Video -> Video
            Ability.Search -> Search
            else -> Voice
        }
    }
}

@Composable
private fun filterName(f: VendorFilter): String = when (f) {
    VendorFilter.All -> stringResource(R.string.vendor_filter_all)
    VendorFilter.Voice -> stringResource(R.string.vendor_filter_voice)
    VendorFilter.Chat -> abilityName(Ability.Chat)
    VendorFilter.Image -> abilityName(Ability.Image)
    VendorFilter.Video -> abilityName(Ability.Video)
    VendorFilter.Search -> abilityName(Ability.Search)
}

/** 目录里点了一家之后去哪:有聊天预设的去填 Key 表单,只有语音的去语音账号,只有搜索的去网页搜索。 */
class VendorDirectoryActions(
    val pick: (Vendor) -> Unit,
    val signIn: () -> Unit,
    val local: () -> Unit,
    val custom: () -> Unit,
)

/**
 * 「添加服务商」目录:上面按名字搜,下面按能做什么筛;每家写清能做什么,已经接好的标「已接」。
 * 账号登录、本地模型、自定义接口放在最下面。
 */
@Composable
internal fun VendorDirectoryContent(added: AddedVendors, initial: VendorFilter, actions: VendorDirectoryActions) {
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(initial) }
    SearchField(query, { query = it }, stringResource(R.string.vendor_search_hint), Modifier.padding(top = 4.dp, bottom = 10.dp),
        onClear = { query = "" })
    // 筛选一行排开,放不下时横着滑
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        VendorFilter.entries.forEach { f ->
            SelectChip(filterName(f), filter == f, { filter = f }, Modifier.testTag("vendor-filter-${f.name}"))
        }
    }
    val q = query.trim()
    val shown = Vendors.all.filter { v ->
        v.abilities.any { it in filter.abilities } && (q.isEmpty() || v.name.contains(q, ignoreCase = true) ||
            v.presets.any { it.contains(q, ignoreCase = true) })
    }
    if (shown.isEmpty()) {
        com.wangzan101.mika.ui.components.FooterNote(stringResource(R.string.vendor_none))
    } else {
        GroupCard {
            shown.forEachIndexed { i, v ->
                val separate = v.abilities.filter { it in v.separate }
                val sub = abilityLine(v.abilities) + if (separate.isNotEmpty()) {
                    "\n" + stringResource(R.string.vendor_separate, separate.map { abilityName(it) }.joinToString(" · "))
                } else ""
                ListRow(null, v.name, sub, first = i == 0, onClick = { actions.pick(v) },
                    modifier = Modifier.testTag("vendor-${v.id}")) {
                    if (added.has(v)) StatusPill(stringResource(R.string.vendor_added), PillTone.Neutral)
                    RowChevron()
                }
            }
        }
    }
    if (q.isEmpty() && (filter == VendorFilter.All || filter == VendorFilter.Chat)) {
        GroupLabel(stringResource(R.string.vendor_other_ways))
        GroupCard {
            ListRow(MikaIcons.Person, stringResource(R.string.vendor_signin), stringResource(R.string.vendor_signin_sub), first = true,
                onClick = actions.signIn, modifier = Modifier.testTag("vendor-signin")) { RowChevron() }
            ListRow(MikaIcons.Phone, stringResource(R.string.vendor_local), "Ollama · LM Studio",
                onClick = actions.local, modifier = Modifier.testTag("vendor-local")) { RowChevron() }
            ListRow(MikaIcons.Link, stringResource(R.string.vendor_custom), stringResource(R.string.vendor_custom_sub),
                onClick = actions.custom, modifier = Modifier.testTag("vendor-custom")) { RowChevron() }
        }
    }
}
