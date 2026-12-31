// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 DFD (dfdx047)
// Additional terms under GPLv3 Section 7(b) apply to DFD (dfdx047) contributions; see NOTICE.

package com.dfdx047.hiddenleaf

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.dfdx047.hiddenleaf.data.GamePaths
import com.dfdx047.hiddenleaf.engine.EngineBridge
import com.dfdx047.hiddenleaf.engine.GameActivity

/**
 * The target of the "Play" shortcuts (the icon on the home screen, and the one in the app icon's long-press menu):
 * it shows nothing and starts the game at once. If the game is not installed yet, the launcher opens instead, so
 * that the person sees what is missing.
 */
class PlayShortcutActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val paths = GamePaths(this)
        val ready = paths.installedMarker.exists() && EngineBridge.isAvailable(this)
        if (ready) {
            runCatching {
                val dir = java.io.File(paths.root, "online")
                java.io.File(dir, "session.txt").delete()
                java.io.File(dir, "training.txt").delete()
                java.io.File(dir, "training_ui.json").delete()
            }
        }
        val target = if (ready) GameActivity::class.java else MainActivity::class.java
        startActivity(
            Intent(this, target)
                .putExtra(GameActivity.EXTRA_FRESH, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        finish()
    }
}
