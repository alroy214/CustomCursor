package com.customcursor.app.accessibility

import org.junit.Assert.*
import org.junit.Test

class NativePointerDisplayStateTest {
    private fun controller(id: Int, alpha: Float) = """
        PointerController:
          Pointer Display ID: $id
          Cursor Controller:
            MouseCursorController:
              alpha: $alpha
    """.trimIndent()
    private fun dump(mouse: String, other: String = "") =
        "PointerChoreographer:\n  MousePointerControllers:\n$mouse\n  TouchPointerControllers:\n$other"

    @Test fun followsVisiblePointerAcrossTabletAndDex() {
        assertEquals(0, NativePointerDisplayState.activeDisplay(dump(controller(0, 1f))))
        assertEquals(7, NativePointerDisplayState.activeDisplay(dump(controller(7, 1f))))
        assertEquals(7, NativePointerDisplayState.activeDisplay(dump(controller(0, 0f) + "\n" + controller(7, 1f))))
    }
    @Test fun keepsPreviousSizeWhenPointerLeavesForPcOrStateIsUnknown() {
        assertNull(NativePointerDisplayState.activeDisplay(dump(controller(0, 0f))))
        assertNull(NativePointerDisplayState.activeDisplay("Permission Denial"))
        assertNull(NativePointerDisplayState.activeDisplay(dump("Pointer Display ID: invalid\nalpha: 1")))
    }
    @Test fun ignoresStylusAndRejectsAmbiguousSimultaneousMousePointers() {
        assertEquals(0, NativePointerDisplayState.activeDisplay(dump(controller(0, 1f), controller(7, 1f))))
        assertNull(NativePointerDisplayState.activeDisplay(dump(controller(0, 1f) + "\n" + controller(7, 1f))))
    }
}
