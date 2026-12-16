/*
 * Montegram — based on exteraGram (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.extras

import android.graphics.Color
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.cdsoftware.ultimate.config.chatLockDialogs
import com.cdsoftware.ultimate.config.chatLockHidePreview
import com.cdsoftware.ultimate.config.chatLockPinHash
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.FileLog
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.LayoutHelper
import java.security.MessageDigest

/**
 * Sohbet kilidi: chosen chats open only after fingerprint/face or the Montegram PIN.
 * Their last message is hidden in the chat list. An unlocked chat stays open for
 * two minutes after you leave it.
 */
object ChatLock {

    private const val GRACE_MS = 2 * 60 * 1000L
    private val unlockedAt = HashMap<String, Long>()

    private fun key(account: Int, dialogId: Long) = "${account}_$dialogId"

    fun lockedKeys(): Set<String> = chatLockDialogs.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    @JvmStatic
    fun isLocked(account: Int, dialogId: Long): Boolean = key(account, dialogId) in lockedKeys()

    @JvmStatic
    fun hidesPreview(account: Int, dialogId: Long): Boolean = chatLockHidePreview && isLocked(account, dialogId)

    fun setLocked(account: Int, dialogId: Long, locked: Boolean) {
        val set = lockedKeys().toMutableSet()
        if (locked) set.add(key(account, dialogId)) else set.remove(key(account, dialogId))
        chatLockDialogs = set.joinToString(",")
    }

    fun hasPin(): Boolean = chatLockPinHash.isNotBlank()

    private fun hash(pin: String): String {
        val d = MessageDigest.getInstance("SHA-256").digest(("montegram-lock:" + pin).toByteArray())
        return d.joinToString("") { "%02x".format(it) }
    }

    fun setPin(pin: String) {
        chatLockPinHash = hash(pin)
    }

    private fun pinMatches(pin: String) = hasPin() && hash(pin) == chatLockPinHash

    /** Leaving a chat starts the two-minute grace period. */
    @JvmStatic
    fun onLeave(account: Int, dialogId: Long) {
        val k = key(account, dialogId)
        if (unlockedAt.containsKey(k)) unlockedAt[k] = System.currentTimeMillis()
    }

    /**
     * Called when a chat screen is shown. For a locked chat it covers the screen until
     * the user proves who they are; cancelling closes the chat.
     */
    @JvmStatic
    fun guard(fragment: BaseFragment, root: View?, account: Int, dialogId: Long) {
        if (!isLocked(account, dialogId) || root !is FrameLayout) return
        val k = key(account, dialogId)
        val last = unlockedAt[k]
        if (last != null && (last == Long.MAX_VALUE || System.currentTimeMillis() - last < GRACE_MS)) return
        if (root.findViewWithTag<View>("montegram_lock") != null) return

        val ctx = root.context
        val cover = LinearLayout(ctx).apply {
            tag = "montegram_lock"
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite))
            isClickable = true
            addView(ImageView(ctx).apply {
                setImageResource(R.drawable.msg_secret)
                setColorFilter(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText))
                scaleType = ImageView.ScaleType.FIT_CENTER
            }, LayoutHelper.createLinear(64, 64, Gravity.CENTER_HORIZONTAL))
            addView(TextView(ctx).apply {
                text = "Kilitli sohbet\nAçmak için dokun"
                gravity = Gravity.CENTER
                textSize = 16f
                setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText))
            }, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 0, 16, 0, 0))
        }
        root.addView(cover, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT.toFloat()))
        cover.bringToFront()
        val unlock = {
            unlockedAt[k] = Long.MAX_VALUE // open while the chat is shown
            root.removeView(cover)
        }
        cover.setOnClickListener { verify(fragment, unlock) { } }
        verify(fragment, unlock) { /* stay covered; tapping tries again */ }
    }

    /** Biometric first (if the phone has it), PIN otherwise or as fallback. */
    fun verify(fragment: BaseFragment, ok: () -> Unit, cancel: () -> Unit) {
        val activity = fragment.parentActivity as? FragmentActivity
        if (activity != null && canUseBiometric(activity)) {
            try {
                val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = ok()
                    override fun onAuthenticationError(code: Int, msg: CharSequence) {
                        if (code == BiometricPrompt.ERROR_NEGATIVE_BUTTON && hasPin()) askPin(fragment, ok, cancel) else cancel()
                    }
                })
                val info = BiometricPrompt.PromptInfo.Builder()
                    .setTitle("Kilitli sohbet")
                    .setSubtitle("Montegram")
                    .setNegativeButtonText(if (hasPin()) "PIN ile aç" else "Vazgeç")
                    .build()
                prompt.authenticate(info)
                return
            } catch (e: Throwable) {
                FileLog.e(e)
            }
        }
        if (hasPin()) askPin(fragment, ok, cancel) else ok() // no way to check: never lock the user out
    }

    private fun canUseBiometric(activity: FragmentActivity): Boolean = try {
        BiometricManager.from(activity).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS
    } catch (e: Throwable) {
        false
    }

    private fun askPin(fragment: BaseFragment, ok: () -> Unit, cancel: () -> Unit) {
        val activity = fragment.parentActivity ?: return
        val edit = org.telegram.ui.Components.EditTextBoldCursor(activity).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            gravity = Gravity.CENTER
            textSize = 22f
            setTextColor(Theme.getColor(Theme.key_dialogTextBlack))
            setHintText("PIN")
            setHintColor(Theme.getColor(Theme.key_dialogTextHint))
            background = null
            setBackgroundColor(Color.TRANSPARENT)
        }
        val box = FrameLayout(activity)
        box.addView(edit, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT.toFloat(), Gravity.CENTER, 24f, 12f, 24f, 0f))
        AlertDialog.Builder(activity)
            .setTitle("PIN gir")
            .setView(box)
            .setPositiveButton("Aç") { _, _ ->
                if (pinMatches(edit.text?.toString().orEmpty())) ok()
                else {
                    org.telegram.ui.Components.BulletinFactory.of(fragment).createSimpleBulletin(R.raw.error, "PIN yanlış").show()
                    cancel()
                }
            }
            .setNegativeButton("Vazgeç") { _, _ -> cancel() }
            .show()
        AndroidUtilities.runOnUIThread({ edit.requestFocus(); AndroidUtilities.showKeyboard(edit) }, 200)
    }

    /** Asks for a new 4–8 digit PIN twice. */
    fun createPin(fragment: BaseFragment, done: () -> Unit) {
        com.cdsoftware.ultimate.ui.TextPrompt.show(fragment, "Yeni PIN (4–8 rakam)", "", "", multiline = false, numeric = true) { first ->
            if (first.length !in 4..8 || first.any { !it.isDigit() }) {
                org.telegram.ui.Components.BulletinFactory.of(fragment).createSimpleBulletin(R.raw.error, "PIN 4–8 rakam olmalı").show()
                return@show
            }
            com.cdsoftware.ultimate.ui.TextPrompt.show(fragment, "PIN'i tekrar gir", "", "", multiline = false, numeric = true) { second ->
                if (first != second) {
                    org.telegram.ui.Components.BulletinFactory.of(fragment).createSimpleBulletin(R.raw.error, "PIN'ler aynı değil").show()
                    return@show
                }
                setPin(first)
                done()
            }
        }
    }
}
