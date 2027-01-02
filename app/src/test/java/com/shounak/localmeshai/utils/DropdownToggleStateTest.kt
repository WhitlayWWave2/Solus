package com.shounak.localmeshai.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DropdownToggleStateTest {
    private var now = 10_000L
    private fun state() = DropdownToggleState { now }

    @Test
    fun secondTapOnTheAnchorClosesTheMenu() {
        val s = state()
        s.toggle()
        assertTrue(s.expanded)
        s.toggle()
        assertFalse(s.expanded)
    }

    @Test
    fun outsideTapThatAlsoHitsTheAnchorDoesNotReopen() {
        val s = state()
        s.toggle()
        // The popup is dismissed on touch-down, then the same tap reaches the anchor's click handler.
        s.dismiss()
        now += 80
        s.toggle()
        assertFalse(s.expanded)
    }

    @Test
    fun anchorOpensAgainAfterTheGuardWindow() {
        val s = state()
        s.toggle(); s.dismiss()
        now += DropdownToggleState.REOPEN_GUARD_MS + 1
        s.toggle()
        assertTrue(s.expanded)
    }
}
