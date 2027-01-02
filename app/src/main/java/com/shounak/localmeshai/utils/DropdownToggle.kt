package com.shounak.localmeshai.utils

import android.os.SystemClock
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import kotlinx.coroutines.delay

/**
 * Open/closed state for a drop-down whose anchor should behave like a normal toggle.
 *
 * Tapping outside a popup dismisses it on ACTION_DOWN, and the same tap then lands on the anchor and would
 * reopen it. A dismissal that happened a moment ago therefore swallows the anchor's click, so a second tap
 * on the anchor closes the menu instead of closing and reopening it.
 */
@Stable
class DropdownToggleState(private val clock: () -> Long = SystemClock::uptimeMillis) {
    var expanded by mutableStateOf(false)
        private set
    private var lastDismissAt = Long.MIN_VALUE / 2

    /** Called by the anchor. Closes when open; opens when closed unless a tap just dismissed the menu. */
    fun toggle() {
        if (expanded) {
            expanded = false
        } else if (clock() - lastDismissAt > REOPEN_GUARD_MS) {
            expanded = true
        }
    }

    /** Called by the menu's dismiss request and after an item is picked. */
    fun dismiss() {
        if (expanded) lastDismissAt = clock()
        expanded = false
    }

    companion object {
        const val REOPEN_GUARD_MS = 400L
    }
}

@Composable
fun rememberDropdownToggleState(): DropdownToggleState = remember { DropdownToggleState() }

/**
 * Keeps the keyboard up while a drop-down opens or closes. If the keyboard was showing when [open] changed
 * and a popup or focus change hides it, the search field takes focus back and the keyboard is shown again.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KeepKeyboardWhileDropdown(open: Boolean, restoreFocusTo: FocusRequester) {
    val imeVisible = WindowInsets.isImeVisible
    val imeNow by rememberUpdatedState(imeVisible)
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(open) {
        val wasVisible = imeVisible
        if (!wasVisible) return@LaunchedEffect
        delay(150)
        if (!imeNow) {
            runCatching { restoreFocusTo.requestFocus() }
            keyboard?.show()
        }
    }
}
