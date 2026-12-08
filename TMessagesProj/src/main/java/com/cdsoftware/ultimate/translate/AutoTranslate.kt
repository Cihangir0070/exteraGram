/*
 * Montegram — based on exteraGram (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.translate

import com.cdsoftware.ultimate.config.autoTranslateIncoming
import com.cdsoftware.ultimate.config.replyInTheirLanguage
import com.cdsoftware.ultimate.config.shouldAutoTranslate
import com.exteragram.messenger.translationProvider
import com.exteragram.messenger.translator.TranslationProviders
import com.exteragram.messenger.translator.TranslatorUtils
import org.telegram.messenger.MessagesController
import org.telegram.messenger.TranslateController
import org.telegram.messenger.UserConfig

/**
 * "Gerçek zamanlı çeviri": chats written in another language are translated as
 * messages arrive, using exteraGram's own chat translation (Google, Yandex,
 * Microsoft — no Premium needed). Replies can be sent in the other side's language
 * with the existing "translate before send" button.
 */
object AutoTranslate {

    /** True when Montegram should switch chat translation on by itself for this dialog. */
    @JvmStatic
    fun isAuto(dialogId: Long): Boolean = try {
        shouldAutoTranslate(dialogId)
    } catch (_: Throwable) {
        false
    }

    /**
     * Language to translate an outgoing draft into: the language detected in this
     * chat, or null to keep the user's own "translate before send" choice.
     */
    @JvmStatic
    fun replyLanguage(account: Int, dialogId: Long): String? {
        if (!autoTranslateIncoming || !replyInTheirLanguage) return null
        val detected = MessagesController.getInstance(account).translateController.getDialogDetectedLanguage(dialogId) ?: return null
        val lang = TranslatorUtils.normalizeLanguageCode(detected) ?: return null
        if (lang.isEmpty() || lang == "und") return null
        val mine = TranslatorUtils.primaryLanguageOf(TranslateController.currentLanguage())
        if (TranslatorUtils.primaryLanguageOf(lang) == mine) return null
        return lang
    }

    /**
     * Turning the feature on also enables the chat translation bar on every account
     * and, if Telegram's own (Premium-only) translator is selected on a free account,
     * switches to Google so it works without Premium.
     */
    @JvmStatic
    fun onEnabled() {
        for (a in 0 until UserConfig.MAX_ACCOUNT_COUNT) {
            val config = UserConfig.getInstance(a)
            if (!config.isClientActivated) continue
            MessagesController.getInstance(a).translateController.setChatTranslateEnabled(true)
        }
        if (TranslationProviders.isTelegram() && !anyPremium()) {
            translationProvider = 1 // Google
        }
    }

    private fun anyPremium(): Boolean {
        for (a in 0 until UserConfig.MAX_ACCOUNT_COUNT) {
            val config = UserConfig.getInstance(a)
            if (config.isClientActivated && config.isPremium) return true
        }
        return false
    }
}
