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
import org.telegram.messenger.secretmedia.EncryptedFileInputStream
import java.io.File
import java.io.FileOutputStream

/**
 * Keeps a copy of one-time ("view once") and timed photos and videos: when one is
 * opened, the already downloaded file is copied to the gallery.
 *
 * Telegram keeps such media encrypted in its cache (name + ".enc", key in the
 * internal cache as name + ".enc.key"); those are decrypted into a temporary copy
 * first, which is deleted again after saving.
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
            val plain = if (file.name.endsWith(".enc")) decrypt(file, message) else file
            if (plain == null) {
                synchronized(saved) { saved.remove(key) }
                toast(context, "Kaydedilemedi: dosyanın şifresi çözülemedi")
                return
            }
            MediaController.saveFile(plain.absolutePath, context, if (isVideo) 1 else 0, null, null, { uri ->
                if (plain != file) plain.delete()
                if (uri != null) toast(context, "Süreli medya galeriye kaydedildi")
                else toast(context, "Kaydedilemedi")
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
        candidates.firstOrNull { it.exists() && it.length() > 0 && !it.name.endsWith(".enc") }?.let { return it }
        // stored encrypted by Telegram
        return candidates.map { if (it.name.endsWith(".enc")) it else File(it.path + ".enc") }
            .firstOrNull { it.exists() && it.length() > 0 }
    }

    /** Decrypts Telegram's encrypted cache copy into a temporary plain file. */
    private fun decrypt(enc: File, message: MessageObject): File? {
        val keyFile = File(FileLoader.getInternalCacheDir(), enc.name + ".key")
        if (!keyFile.exists()) return null
        val plainName = enc.name.removeSuffix(".enc")
        var ext = plainName.substringAfterLast('.', "")
        if (ext.isEmpty() || ext.length > 5) ext = if (message.isVideo || message.isRoundVideo) "mp4" else "jpg"
        val dir = FileLoader.getDirectory(FileLoader.MEDIA_DIR_CACHE) ?: return null
        val out = File(dir, "montegram_${message.dialogId}_${message.id}.$ext")
        return try {
            EncryptedFileInputStream(enc, keyFile).use { input ->
                FileOutputStream(out).use { output ->
                    // only read(b, off, len) decrypts; copyTo would call read(b) and copy ciphertext
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf, 0, buf.size)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                    }
                }
            }
            if (out.length() > 0) out else null
        } catch (e: Throwable) {
            FileLog.e(e)
            out.delete()
            null
        }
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
