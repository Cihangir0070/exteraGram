/*
 * AyuGram Ultimate (working name) — based on exteraGram
 * (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

@file:JvmName("UltimateConfig")

package com.cdsoftware.ultimate.config

import com.cdsoftware.ultimate.links.LinkCleaner
import com.cdsoftware.ultimate.privacy.GhostPolicy
import com.cdsoftware.ultimate.privacy.GhostPolicy.DialogType
import com.cdsoftware.ultimate.privacy.GhostPolicy.Packet
import com.cdsoftware.ultimate.privacy.GhostPolicy.Rule
import com.exteragram.messenger.GSON
import com.exteragram.messenger.config.BooleanPref
import com.exteragram.messenger.config.IntegerPref
import com.exteragram.messenger.config.StringPref
import com.exteragram.messenger.config.StringSetPref
import com.google.gson.annotations.SerializedName
import com.google.gson.reflect.TypeToken
import org.telegram.messenger.FileLog

/*
 * Every Ultimate setting lives here. They use exteraGram's delegates, so each
 * one is persisted in exteraGram's preferences file and is included in its
 * (encrypted) settings backup and restore automatically.
 * Keys carry an "ult_" prefix so they never collide with upstream keys.
 */

// ---- 1. Privacy centre (Ghost Mode) — wired to the Ayu engine in stage 3 ----
var ghostActiveProfile by StringPref("normal", "ult_ghostActiveProfile")
var ghostToggleInDrawer by BooleanPref(true, "ult_ghostToggleInDrawer")
var ghostMarkReadAfterSend by BooleanPref(true, "ult_ghostMarkReadAfterSend")
var ghostOfflineAfterSend by BooleanPref(false, "ult_ghostOfflineAfterSend")
private var ghostRulesJson by StringPref("", "ult_ghostRules")
// What the "Ghost" profile hides. Each can be turned off on its own.
var ghostHideRead by BooleanPref(true, "ult_ghostHideRead")
var blockWatch by BooleanPref(true, "ult_blockWatch")
var ghostHideOnline by BooleanPref(true, "ult_ghostHideOnline")
var ghostHideTyping by BooleanPref(true, "ult_ghostHideTyping")
var ghostHideRecording by BooleanPref(true, "ult_ghostHideRecording")
var ghostHideStories by BooleanPref(true, "ult_ghostHideStories")

// ---- 2. Message management (Ayu message history) ----
var saveDeletedMessages by BooleanPref(false, "ult_saveDeletedMessages") // opt-in with consent dialog
var saveEditedMessages by BooleanPref(false, "ult_saveEditedMessages") // opt-in with consent dialog
var saveMediaInHistory by BooleanPref(true, "ult_saveMediaInHistory")
var saveHistoryForBots by BooleanPref(false, "ult_saveHistoryForBots")
var deletedMark by StringPref("🧹", "ult_deletedMark")
var editedMark by StringPref("✏️", "ult_editedMark")
var regexFiltersEnabled by BooleanPref(false, "ult_regexFiltersEnabled")
var filterWords by StringPref("", "ult_filterWords")
var filterBlockedUsers by BooleanPref(false, "ult_filterBlockedUsers")
var filterInPrivate by BooleanPref(false, "ult_filterInPrivate")

// ---- 4. Media & download centre (stage 6) ----
var downloadMaxParallel by IntegerPref(3, "ult_downloadMaxParallel")
var downloadAutoRetry by IntegerPref(3, "ult_downloadAutoRetry")
var downloadSkipDuplicates by BooleanPref(true, "ult_downloadSkipDuplicates")
var downloadTreeUri by StringPref("", "ult_downloadTreeUri")
var downloadCentreButtonInChat by BooleanPref(true, "ult_downloadCentreButtonInChat")

// ---- 8. Security centre ----
var cleanTrackingParams by BooleanPref(true, "ult_cleanTrackingParams")
var extraTrackingParams by StringSetPref(emptySet(), "ult_extraTrackingParams")
var confirmExternalLinks by BooleanPref(false, "ult_confirmExternalLinks")

// ---- 6. AI centre: nothing leaves the device until this is true ----
var aiConsentGiven by BooleanPref(false, "ult_aiConsentGiven")

/* ---------------------------------------------------------------------- */

private data class StoredRule(
    @SerializedName("t") val target: String,
    @SerializedName("p") val packet: String,
    @SerializedName("r") val rule: String
)

/**
 * Touches every delegate so its key is registered with exteraGram's backup
 * list before a backup runs. Call once from ApplicationLoader.onCreate (stage 2 hook).
 */
fun init() {
    ghostActiveProfile; ghostToggleInDrawer; ghostMarkReadAfterSend; ghostOfflineAfterSend; ghostRulesJson
    ghostHideRead; ghostHideOnline; ghostHideTyping; ghostHideRecording; ghostHideStories
    saveDeletedMessages; saveEditedMessages; saveMediaInHistory; saveHistoryForBots
    deletedMark; editedMark; regexFiltersEnabled; filterWords; filterBlockedUsers; filterInPrivate; blockWatch
    downloadMaxParallel; downloadAutoRetry; downloadSkipDuplicates; downloadTreeUri; downloadCentreButtonInChat
    cleanTrackingParams; extraTrackingParams; confirmExternalLinks; aiConsentGiven
}

/** Lazily built, rebuilt after any rule change. */
@Volatile
private var policyCache: GhostPolicy? = null

fun ghostPolicy(): GhostPolicy {
    policyCache?.let { return it }
    val p = GhostPolicy()
    try {
        if (ghostRulesJson.isNotEmpty()) {
            val type = object : TypeToken<List<StoredRule>>() {}.type
            val list: List<StoredRule> = GSON.fromJson(ghostRulesJson, type) ?: emptyList()
            for (r in list) {
                val packet = Packet.valueOf(r.packet)
                val rule = Rule.valueOf(r.rule)
                if (r.target.startsWith("type:")) {
                    p.setTypeRule(DialogType.valueOf(r.target.removePrefix("type:")), packet, rule)
                } else {
                    p.setDialogRule(r.target.toLong(), packet, rule)
                }
            }
        }
    } catch (e: Exception) {
        // A corrupt rule set must never block sending: fall back to profile defaults.
        FileLog.e(e)
    }
    p.addProfile(
        GhostPolicy.Profile(
            "ghost", "Ghost", mapOf(
                Packet.READ to !ghostHideRead,
                Packet.ONLINE to !ghostHideOnline,
                Packet.TYPING to !ghostHideTyping,
                Packet.RECORDING to !ghostHideRecording,
                Packet.UPLOAD to !ghostHideRecording,
                Packet.STORY_VIEW to !ghostHideStories,
            )
        )
    )
    p.activate(ghostActiveProfile)
    policyCache = p
    return p
}

/** Call after changing any ghostHide* option so the next packet uses it. */
fun invalidateGhostPolicy() {
    policyCache = null
}

val isGhostModeOn: Boolean
    get() = ghostActiveProfile == "ghost"

fun setGhostDialogRule(dialogId: Long, packet: Packet, rule: Rule) = editRules { rules ->
    rules.removeAll { it.target == dialogId.toString() && it.packet == packet.name }
    if (rule != Rule.INHERIT) rules += StoredRule(dialogId.toString(), packet.name, rule.name)
}

fun setGhostTypeRule(type: DialogType, packet: Packet, rule: Rule) = editRules { rules ->
    rules.removeAll { it.target == "type:${type.name}" && it.packet == packet.name }
    if (rule != Rule.INHERIT) rules += StoredRule("type:${type.name}", packet.name, rule.name)
}

/** Dialogs that have at least one per-chat Ghost rule, newest edit last. */
fun ghostRuleDialogs(): List<Long> {
    val type = object : TypeToken<List<StoredRule>>() {}.type
    val rules: List<StoredRule> = try {
        GSON.fromJson<List<StoredRule>>(ghostRulesJson, type) ?: emptyList()
    } catch (e: Exception) {
        emptyList()
    }
    return rules.mapNotNull { it.target.toLongOrNull() }.distinct()
}

/** One-tap profile switch from the drawer or the privacy centre. */
fun switchGhostProfile(id: String): Boolean {
    if (!ghostPolicy().activate(id)) return false
    ghostActiveProfile = id
    return true
}

private fun editRules(block: (MutableList<StoredRule>) -> Unit) {
    val type = object : TypeToken<List<StoredRule>>() {}.type
    val rules: MutableList<StoredRule> = try {
        (GSON.fromJson<List<StoredRule>>(ghostRulesJson, type) ?: emptyList()).toMutableList()
    } catch (e: Exception) {
        mutableListOf()
    }
    block(rules)
    ghostRulesJson = GSON.toJson(rules)
    policyCache = null
}

/* ---------------------------------------------------------------------- */

@Volatile
private var cleanerCache: Pair<Set<String>, LinkCleaner>? = null

/** Cleans a link if the setting is on; otherwise returns it unchanged. */
fun cleanLink(url: String?): String? {
    if (url == null || !cleanTrackingParams) return url
    val extra = extraTrackingParams
    val cached = cleanerCache
    val cleaner = if (cached != null && cached.first == extra) cached.second
    else LinkCleaner(LinkCleaner.DEFAULT_PARAMS, extra).also { cleanerCache = extra to it }
    return cleaner.clean(url)
}
