package com.customcursor.app

import com.customcursor.app.model.CursorShape
import org.junit.Assert.assertEquals
import org.junit.Test

class CursorHotspotTest {
    @Test fun symmetricShapesAreCentered() {
        for (shape in listOf(CursorShape.CIRCLE, CursorShape.DIAMOND, CursorShape.STAR)) {
            assertEquals(.5f, shape.hotspotX, 0f)
            assertEquals(.5f, shape.hotspotY, 0f)
        }
    }
    @Test fun tipAndCrosshairRemainAtPointer() {
        assertEquals(0f, CursorShape.ARROW.hotspotX, 0f)
        assertEquals(0f, CursorShape.ARROW.hotspotY, 0f)
        assertEquals(0f, CursorShape.CROSSHAIR.hotspotX, 0f)
        assertEquals(0f, CursorShape.CROSSHAIR.hotspotY, 0f)
        assertEquals(.47f, CursorShape.HAND.hotspotX, 0f)
        assertEquals(.10f, CursorShape.HAND.hotspotY, 0f)
    }
}
