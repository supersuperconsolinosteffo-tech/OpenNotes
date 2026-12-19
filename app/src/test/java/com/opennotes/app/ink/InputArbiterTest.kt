package com.opennotes.app.ink

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InputArbiterTest {
    private val stylus = 2
    private val eraser = 4
    private val finger = 1

    @Test
    fun stylusOnlyIsDefaultAndStillAcceptsTheEraserTool() {
        val gate = InputArbiter()
        assertTrue(gate.accept(stylus, stylus, eraser, finger, 100L))
        assertTrue(gate.accept(eraser, stylus, eraser, finger, 110L))
        assertFalse(gate.accept(finger, stylus, eraser, finger, 120L))
    }

    @Test
    fun rejectedFingerDoesNotPreventSubsequentStylusInput() {
        val gate = InputArbiter()
        assertFalse(gate.accept(finger, stylus, eraser, finger, 100L))
        assertTrue(gate.accept(stylus, stylus, eraser, finger, 101L))
    }

    @Test
    fun fingerInkOptInStillBlocksFingerNearRecentStylusInput() {
        val gate = InputArbiter(stylusOnly = false)
        assertTrue(gate.accept(stylus, stylus, eraser, finger, 1_000L))
        assertFalse(gate.accept(finger, stylus, eraser, finger, 1_100L))
        assertTrue(gate.accept(finger, stylus, eraser, finger, 1_400L))
    }
}
