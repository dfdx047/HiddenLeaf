// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 DFD (dfdx047)
// Additional terms under GPLv3 Section 7(b) apply to DFD (dfdx047) contributions; see NOTICE.

package com.dfdx047.hiddenleaf.touch

import android.content.Context
import android.view.View

/** What the in-game overlay and the launcher's editor need of an on-screen controller, whichever layout it is. */
interface TouchListener {
    fun onPad(buttons: Int, lx: Int, ly: Int, rx: Int, ry: Int) {}
    fun onMenu() {}
    fun onOptions() {}
    fun onConfigChanged(config: TouchConfig) {}
    fun onEditDone() {}
}

interface TouchSurface {
    var listener: TouchListener?
    var config: TouchConfig
    var editing: Boolean
    var suppressed: Boolean
    var hiddenForPad: Boolean
    /** The scene shown no matter what the game says (the launcher's preview); null: the game's. */
    var previewScene: PadScene?
}

/** The view of the layout the config asks for: the game-specific one (default) or the classic generic pad. */
fun createTouchSurface(context: Context, config: TouchConfig, editing: Boolean = false): TouchSurface =
    if (config.layout == TouchLayout.CLASSIC) ClassicPadView(context, config, editing) else NinjaPadView(context, config, editing)

val TouchSurface.view: View get() = this as View
