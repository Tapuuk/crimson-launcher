package com.phonelauncher.app

import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import androidx.test.platform.app.InstrumentationRegistry

/**
 * On 16 KB page devices Android puts its page-size compatibility notice over the app's first activity after
 * each install, and it takes focus and touches. Only that system dialog is closed, with its own OK button, and every
 * close is logged. Once the natives are 16 KB aligned the notice stops appearing and this finds nothing.
 */
object PageSizeNotice {
    private const val TAG = "PageSizeNotice"
    private const val TITLE = "Android App Compatibility"
    private const val OK = "OK"

    @Volatile var dismissed = 0
        private set

    fun dismiss() {
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        repeat(3) {
            val root = ui.rootInActiveWindow ?: return
            if (root.packageName != "android") return
            if (root.findAccessibilityNodeInfosByText(TITLE).none { it.text?.toString() == TITLE }) return
            val ok = root.findAccessibilityNodeInfosByText(OK).firstOrNull {
                it.text?.toString() == OK && it.isClickable && it.className == Button::class.java.name
            }
            if (ok == null) {
                Log.w(TAG, "Android's 16 KB page-size notice is showing but has no OK button; leaving it")
                return
            }
            val clicked = ok.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            dismissed++
            Log.i(TAG, "dismissed Android's 16 KB page-size notice with OK: clicked $clicked")
            Thread.sleep(1_000)
        }
    }
}
