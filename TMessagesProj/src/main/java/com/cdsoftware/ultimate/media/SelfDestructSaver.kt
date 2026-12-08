/*
 * Montegram — based on exteraGram (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.media

import android.content.Context
import android.widget.Toast
import com.cdsoftware.ultimate.config.keepSelfDestructMedia
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.FileLoader
import org.telegram.messenger.FileLog
import org.telegram.messenger.MediaController
import org.telegram.messenger.MessageObject
import java.io.File

/**
 * Keeps a copy of one-time ("view once") and timed photos and videos: when one is
 * opened, the already downloaded file is copied to the gallery under Montegram.
 * Files of secret chats stay encrypted on disk (".enc") and are skipped.
 */
object SelfDestructSaver {

    private val saved = HashSet<String>()

    @JvmStatic
    fun isEnabled(): Boolean = keepSelfDestructMedia

    /** Called when the secret media viewer opens a message. */
    @JvmStatic
    fun onOpened(account: Int, message: MessageObject?, context: Context?) {
        if (!keepSelfDestructMedia || message == null || context == null) return
        try {
            val file = findFile(account, message) ?: run {
                toast(context, "Kaydedilemedi: dosya henüz inmemiş")
                return
            }
            val key = "${message.dialogId}_${message.id}"
            synchronized(saved) {
                if (!saved.add(key)) return
            }
            val isVideo = message.isVideo || message.isRoundVideo || message.isGif
            MediaController.saveFile(file.absolutePath, context, if (isVideo) 1 else 0, null, null, { uri ->
                if (uri != null) toast(context, "Süreli medya galeriye kaydedildi")
            }, false)
        } catch (e: Throwable) {
            FileLog.e(e)
        }
    }

    private fun findFile(account: Int, message: MessageObject): File? {
        val owner = message.messageOwner ?: return null
        val candidates = ArrayList<File>()
        if (!owner.attachPath.isNullOrEmpty()) candidates += File(owner.attachPath)
        val loader = FileLoader.getInstance(account)
        candidates += loader.getPathToMessage(owner)
        val document = message.document
        if (document != null) {
            candidates += loader.getPathToAttach(document, true)
        } else {
            val size = FileLoader.getClosestPhotoSizeWithSize(message.photoThumbs, AndroidUtilities.getPhotoSize())
            if (size != null) {
                candidates += loader.getPathToAttach(size, true)
                candidates += loader.getPathToAttach(size)
            }
        }
        return candidates.firstOrNull { it.exists() && it.length() > 0 && !it.name.endsWith(".enc") }
    }

    private fun toast(context: Context, text: String) {
        AndroidUtilities.runOnUIThread {
            try {
                Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
            } catch (_: Throwable) {
            }
        }
    }
}
