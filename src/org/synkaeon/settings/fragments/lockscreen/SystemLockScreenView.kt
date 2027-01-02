/*
 * SPDX-FileCopyrightText: Synkaeon
 * SPDX-License-Identifier: Apache-2.0
 */

package org.synkaeon.settings.fragments.lockscreen

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.Message
import android.os.RemoteException
import android.util.AttributeSet
import android.util.Log
import android.view.SurfaceControlViewHost
import android.view.SurfaceView
import android.view.View
import android.view.ViewTreeObserver
import com.android.settingslib.utils.ThreadUtils

/**
 * The lock screen as SystemUI draws it, without the wallpaper, to lie over a picture of it. It is
 * see-through and takes no touches, so what is below still scrolls.
 *
 * It is drawn above the window of the page, so it only shows while nothing of the page can cover it.
 * [onShownChanged] tells when a preview that the page draws itself has to stand in: always, if
 * SystemUI gives none.
 */
class SystemLockScreenView(context: Context, attrs: AttributeSet?) : SurfaceView(context, attrs) {

    var onShownChanged: ((Boolean) -> Unit)? = null

    /** Hides the preview while the page moves the picture or covers it. */
    var isHeldBack = false
        set(value) {
            if (field == value) return
            field = value
            updateShown()
        }

    private var style: Map<String, String>? = null
    private var callback: Message? = null
    private var surfacePackage: SurfaceControlViewHost.SurfacePackage? = null
    /** Only the answer to the last request counts. */
    private var request = 0
    private var isReady = false
    private var isShownNow = false
    private val visibleRect = Rect()

    private val scrollListener = ViewTreeObserver.OnScrollChangedListener { updateShown() }
    private val ready = Runnable {
        isReady = true
        updateShown()
    }

    init {
        setZOrderOnTop(true)
        holder.setFormat(PixelFormat.TRANSPARENT)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        alpha = 0f
    }

    /** Shows the lock screen with [values], by the name of the setting, over the stored ones. */
    fun show(values: Map<String, String>) {
        if (values == style) return
        style = values
        val message = callback
        if (message == null) {
            open()
            return
        }
        try {
            message.replyTo.send(
                Message.obtain().apply {
                    what = MESSAGE_ID_STYLE
                    data = Bundle().apply { putBundle(KEY_STYLE, bundleOf(values)) }
                }
            )
            waitUntilDrawn()
        } catch (e: RemoteException) {
            Log.w(TAG, "The preview of SystemUI has ended", e)
            close()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnScrollChangedListener(scrollListener)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnScrollChangedListener(scrollListener)
        close()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == View.VISIBLE) open() else close()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        close()
        post { open() }
    }

    private fun open() {
        val values = style ?: return
        if (callback != null || !isAttachedToWindow || windowVisibility != View.VISIBLE) return
        val token = hostToken ?: return
        if (width == 0 || height == 0 || !hasScreenRatio()) return
        val bundle =
            Bundle().apply {
                putBinder("host_token", token)
                putInt("width", width)
                putInt("height", height)
                putInt("display_id", context.displayId)
                putBundle(KEY_STYLE, bundleOf(values))
            }
        val number = ++request
        val resolver = context.applicationContext.contentResolver
        // Not post(), which a detached view keeps to itself: the preview has to be ended
        val mainExecutor = context.mainExecutor
        ThreadUtils.postOnBackgroundThread(Runnable {
            val answer =
                try {
                    resolver.call(PROVIDER, "get_preview", null, bundle)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "No preview from SystemUI", e)
                    null
                }
            mainExecutor.execute { onAnswer(number, values, answer) }
        })
    }

    private fun onAnswer(number: Int, values: Map<String, String>, answer: Bundle?) {
        val newPackage =
            answer?.getParcelable(
                "surface_package",
                SurfaceControlViewHost.SurfacePackage::class.java,
            )
        val newCallback = answer?.getParcelable("callback", Message::class.java)
        if (newPackage == null || newCallback?.replyTo == null) return
        if (number != request || !isAttachedToWindow) {
            end(newPackage, newCallback)
            return
        }
        surfacePackage = newPackage
        callback = newCallback
        setChildSurfacePackage(newPackage)
        waitUntilDrawn()
        // The page moved on while SystemUI was drawing
        val latest = style
        if (latest != null && latest != values) {
            style = null
            show(latest)
        }
    }

    private fun close() {
        request++
        removeCallbacks(ready)
        isReady = false
        updateShown()
        callback?.let { end(surfacePackage, it) }
        callback = null
        surfacePackage = null
    }

    private fun end(surface: SurfaceControlViewHost.SurfacePackage?, callback: Message) {
        try {
            callback.replyTo.send(Message.obtain().apply { what = MESSAGE_ID_END })
        } catch (e: RemoteException) {
            // It has ended already
        }
        surface?.release()
    }

    /** SystemUI does not tell when the picture has changed. */
    private fun waitUntilDrawn() {
        removeCallbacks(ready)
        isReady = false
        updateShown()
        postDelayed(ready, DRAW_TIME_MS)
    }

    private fun updateShown() {
        val show = isReady && !isHeldBack && isWholeInSight()
        if (show == isShownNow) return
        isShownNow = show
        alpha = if (show) 1f else 0f
        onShownChanged?.invoke(show)
    }

    private fun isWholeInSight() =
        getGlobalVisibleRect(visibleRect) &&
            visibleRect.width() == width &&
            visibleRect.height() == height

    /** SystemUI draws the screen as it is held now, and the picture always stands on a phone. */
    private fun hasScreenRatio(): Boolean {
        val screen = Point()
        context.display.getRealSize(screen)
        return (screen.x > screen.y) == (width > height)
    }

    private fun bundleOf(values: Map<String, String>) =
        Bundle().apply { for ((key, value) in values) putString(key, value) }

    private companion object {
        const val TAG = "SystemLockScreenView"
        val PROVIDER: Uri = Uri.parse("content://com.android.systemui.customization")

        // LockscreenPreviewStyle of SystemUI
        const val KEY_STYLE = "synkaeon_lockscreen_style"
        const val MESSAGE_ID_STYLE = 5102

        /** Any number that SystemUI does not know ends the preview. */
        const val MESSAGE_ID_END = 0

        const val DRAW_TIME_MS = 250L
    }
}
