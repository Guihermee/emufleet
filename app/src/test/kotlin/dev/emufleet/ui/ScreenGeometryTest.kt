package dev.emufleet.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntOffset
import dev.emufleet.ui.player.ScreenGeometry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ScreenGeometryTest {
    // A 1000x2000 device shown in a 500x1000 view: scale 0.5, no letterboxing.
    @Test
    fun `portrait maps corners directly`() {
        val g = ScreenGeometry(Size(500f, 1000f), 1000, 2000, rotation = 0)
        assertEquals(IntOffset(0, 0), g.toDevice(Offset(0f, 0f)))
        assertEquals(IntOffset(500, 1000), g.toDevice(Offset(250f, 500f)))
        assertNull(g.toDevice(Offset(-10f, 10f)))
    }

    // Landscape (ROTATION_90): the device is shown 2000x1000, scaled 0.5 into a 1000x500 view.
    @Test
    fun `landscape undoes the rotation`() {
        val g = ScreenGeometry(Size(1000f, 500f), 1000, 2000, rotation = 1)
        // Content is rotated counter-clockwise, so the view's top-left is the device's top-right.
        assertEquals(IntOffset(999, 0), g.toDevice(Offset(0f, 0f)))
        // The view's bottom-left is the device's top-left.
        assertEquals(IntOffset(0, 0), g.toDevice(Offset(0f, 500f), clamp = true))
        assertEquals(IntOffset(500, 1000), g.toDevice(Offset(500f, 250f)))
    }
}
