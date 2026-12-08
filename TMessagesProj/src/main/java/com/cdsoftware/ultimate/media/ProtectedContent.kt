/*
 * Montegram — based on exteraGram (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.media

import com.cdsoftware.ultimate.config.unlockProtectedContent
import org.telegram.tgnet.TLRPC
import org.telegram.tgnet.tl.TL_stories

/**
 * "Korumalı içeriği aç": lets this device save, copy and screenshot messages and
 * stories whose sender turned on content protection.
 *
 * Only what this phone shows is changed. Forwarding protected messages is still
 * refused by Telegram's servers. Chat objects are never modified, so an admin's
 * own "restrict saving content" switch keeps showing its real value.
 */
object ProtectedContent {

    @JvmStatic
    fun isEnabled(): Boolean = try {
        unlockProtectedContent
    } catch (_: Throwable) {
        false // preferences not ready yet (very early start-up)
    }

    /** Called for every message read from the network or the local database. */
    @JvmStatic
    fun onMessage(message: TLRPC.Message?) {
        if (message != null && message.noforwards && isEnabled()) {
            message.noforwards = false
        }
    }

    /** Called for every story read from the network or the local database. */
    @JvmStatic
    fun onStory(story: TL_stories.StoryItem?) {
        if (story != null && story.noforwards && isEnabled()) {
            story.noforwards = false
        }
    }
}
