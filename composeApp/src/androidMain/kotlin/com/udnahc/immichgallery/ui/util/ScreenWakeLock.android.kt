package com.udnahc.immichgallery.ui.util

import android.app.Activity
import android.content.ContextWrapper
import android.view.View
import android.view.Window
import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider

@Composable
actual fun rememberScreenWakeLock(): ScreenWakeLock {
    val window = LocalView.current.presentingWindow()
    return remember(window) { AndroidScreenWakeLock(window) }
}

private fun View.presentingWindow(): Window? {
    if (this is DialogWindowProvider) return window
    var ancestor = parent
    while (ancestor != null) {
        if (ancestor is DialogWindowProvider) return ancestor.window
        ancestor = ancestor.parent
    }
    return generateSequence(context) { (it as? ContextWrapper)?.baseContext }
        .filterIsInstance<Activity>().firstOrNull()?.window
}

private class AndroidScreenWakeLock(private val window: Window?) : ScreenWakeLock {
    private var held = false

    override fun acquire() {
        if (held || window == null) return
        held = true
        val count = owners[window] ?: 0
        if (count == 0) window.addFlags(FLAG_KEEP_SCREEN_ON)
        owners[window] = count + 1
    }

    override fun release() {
        if (!held || window == null) return
        held = false
        val count = owners.getValue(window) - 1
        if (count == 0) {
            owners.remove(window)
            window.clearFlags(FLAG_KEEP_SCREEN_ON)
        } else owners[window] = count
    }

    private companion object {
        val owners = mutableMapOf<Window, Int>()
    }
}
