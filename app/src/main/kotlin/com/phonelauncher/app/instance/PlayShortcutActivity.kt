package com.phonelauncher.app.instance

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import com.phonelauncher.app.MainActivity
import com.phonelauncher.app.launch.LaunchController
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Where a pinned instance shortcut lands. It isn't exported: the home screen starts it on our behalf, and no other
 * app can, so a Play can only come from a shortcut we made.
 */
@AndroidEntryPoint
class PlayShortcutActivity : ComponentActivity() {
    @Inject lateinit var launcher: LaunchController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = if (savedInstanceState == null && intent?.action == InstanceShortcuts.ACTION_PLAY) {
            intent.getStringExtra(InstanceShortcuts.EXTRA_INSTANCE_ID)
        } else {
            null
        }
        if (id != null && launcher.resumeIfRunning(id)) {
            finish()
            return
        }
        id?.let(launcher::play)
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
        finish()
    }
}
