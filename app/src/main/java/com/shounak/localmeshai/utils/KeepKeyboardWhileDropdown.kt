package com.shounak.localmeshai.utils

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import kotlinx.coroutines.delay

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
