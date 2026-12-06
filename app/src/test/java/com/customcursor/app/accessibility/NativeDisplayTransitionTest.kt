package com.customcursor.app.accessibility

import org.junit.Assert.*
import org.junit.Test

class NativeDisplayTransitionTest {
    @Test fun normalCrossingsAreImmediate() {
        val transition = NativeDisplayTransition()
        assertEquals(0, transition.observe(0, 0))
        assertEquals(7, transition.observe(7, 100))
        assertEquals(0, transition.observe(0, 200))
    }

    @Test fun briefReversalDoesNotSwapButSustainedReversalSettles() {
        val transition = NativeDisplayTransition()
        transition.observe(0, 0)
        assertEquals(7, transition.observe(7, 100))
        assertNull(transition.observe(0, 110))
        assertTrue(transition.pending)
        assertNull(transition.observe(7, 120))
        assertFalse(transition.pending)
        assertNull(transition.observe(0, 130))
        assertEquals(0, transition.observe(0, 140))
    }

    @Test fun unknownOrPcStateNeverAppliesStaleCandidate() {
        val transition = NativeDisplayTransition()
        transition.observe(0, 0)
        assertNull(transition.observe(7, 10))
        assertNull(transition.observe(null, 50))
        assertFalse(transition.pending)
        assertNull(transition.observe(0, 60))
    }
}
