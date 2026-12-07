package com.udnahc.immichgallery.ui.util

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import platform.UIKit.UIApplication

@Composable
actual fun rememberScreenWakeLock(): ScreenWakeLock {
    return remember { IosScreenWakeLock() }
}

private class IosScreenWakeLock : ScreenWakeLock {
    private var held = false

    override fun acquire() {
        if (held) return
        held = true
        if (owners++ == 0) UIApplication.sharedApplication.idleTimerDisabled = true
    }

    override fun release() {
        if (!held) return
        held = false
        if (--owners == 0) UIApplication.sharedApplication.idleTimerDisabled = false
    }

    private companion object {
        var owners = 0
    }
}
