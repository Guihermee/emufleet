package dev.emufleet.ui.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.emufleet.domain.keymap.GameControl
import dev.emufleet.domain.keymap.Keymap
import dev.emufleet.ui.theme.EmuColors
import java.awt.event.KeyEvent
import kotlin.math.hypot
import kotlin.math.min

/** Short label for an AWT key code: `W`, `Space`, `↑`... */
fun keyLabel(code: Int): String = when (code) {
    0 -> "?"
    KeyEvent.VK_UP -> "↑"
    KeyEvent.VK_DOWN -> "↓"
    KeyEvent.VK_LEFT -> "←"
    KeyEvent.VK_RIGHT -> "→"
    KeyEvent.VK_SPACE -> "Space"
    else -> KeyEvent.getKeyText(code)
}

/** Callbacks of the controls editor. */
class KeymapEditorActions(
    val onSelect: (String?) -> Unit,
    val onMove: (id: String, x: Float, y: Float) -> Unit,
    val onResize: (id: String, delta: Float) -> Unit,
    val onKey: (keyCode: Int) -> Unit,
    val onDelete: () -> Unit,
)

/**
 * Draws game controls on top of the screen. While [editing], controls can be selected, dragged,
 * resized (mouse wheel on a joystick) and given a key; otherwise the overlay is a passive hint and
 * every click goes through to the game.
 */
@Composable
fun KeymapOverlay(
    keymap: Keymap,
    deviceWidth: Int,
    deviceHeight: Int,
    rotation: Int,
    editing: Boolean,
    selectedId: String?,
    actions: KeymapEditorActions?,
    modifier: Modifier = Modifier,
) {
    val text = rememberTextMeasurer()
    val focus = remember { FocusRequester() }
    val currentKeymap by rememberUpdatedState(keymap)
    val currentSelected by rememberUpdatedState(selectedId)
    LaunchedEffect(editing) { if (editing) focus.requestFocus() }

    var base = modifier.fillMaxSize()
    if (editing && actions != null) {
        base = base
            .onPreviewKeyEvent { event ->
                val awt = event.awt() ?: return@onPreviewKeyEvent false
                if (event.type != KeyEventType.KeyDown || awt.id != KeyEvent.KEY_PRESSED) return@onPreviewKeyEvent true
                when (awt.keyCode) {
                    KeyEvent.VK_DELETE -> actions.onDelete()
                    KeyEvent.VK_ESCAPE -> actions.onSelect(null)
                    else -> actions.onKey(awt.keyCode)
                }
                true
            }
            .focusRequester(focus)
            .focusable()
            .pointerInput(rotation, deviceWidth, deviceHeight) {
                awaitPointerEventScope {
                    var dragging: String? = null
                    var grabOffset = Offset.Zero
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull() ?: continue
                        val g = ScreenGeometry(Size(size.width.toFloat(), size.height.toFloat()), deviceWidth, deviceHeight, rotation)
                        when (event.type) {
                            PointerEventType.Press -> {
                                focus.requestFocus()
                                val hit = hitTest(currentKeymap, g, change.position, density)
                                actions.onSelect(hit?.id)
                                dragging = hit?.id
                                grabOffset = hit?.let { change.position - g.fromDisplay(it.x, it.y) } ?: Offset.Zero
                            }
                            PointerEventType.Move -> dragging?.let { id ->
                                val d = g.toDisplay(change.position - grabOffset)
                                actions.onMove(id, d.x.coerceIn(0f, 1f), d.y.coerceIn(0f, 1f))
                            }
                            PointerEventType.Release -> dragging = null
                            PointerEventType.Scroll -> {
                                val target = hitTest(currentKeymap, g, change.position, density)
                                    ?: currentKeymap.controls.firstOrNull { it.id == currentSelected }
                                if (target is GameControl.Dpad) actions.onResize(target.id, -change.scrollDelta.y * 0.01f)
                            }
                        }
                        change.consume()
                    }
                }
            }
    }

    Canvas(base) {
        val g = ScreenGeometry(size, deviceWidth, deviceHeight, rotation)
        if (editing) {
            // Dim the game a little so the controls stand out while editing.
            drawRect(Color.Black.copy(alpha = 0.35f), topLeft = g.drawnTopLeft, size = g.drawnSize)
        }
        keymap.controls.forEach { control ->
            val center = g.fromDisplay(control.x, control.y)
            val selected = control.id == selectedId
            val alpha = if (editing) 1f else 0.45f
            when (control) {
                is GameControl.Tap -> drawTap(text, center, control, selected, alpha)
                is GameControl.Dpad -> drawDpad(text, center, control, dpadRadiusPx(control, g), selected, alpha)
            }
        }
    }
}

private fun dpadRadiusPx(pad: GameControl.Dpad, g: ScreenGeometry): Float =
    pad.radius * min(g.drawnSize.width, g.drawnSize.height)

private fun hitTest(keymap: Keymap, g: ScreenGeometry, position: Offset, density: Float): GameControl? =
    keymap.controls.lastOrNull { c ->
        val center = g.fromDisplay(c.x, c.y)
        val distance = hypot(position.x - center.x, position.y - center.y)
        when (c) {
            is GameControl.Tap -> distance <= TAP_RADIUS_DP * density * 1.3f
            is GameControl.Dpad -> distance <= dpadRadiusPx(c, g)
        }
    }

private const val TAP_RADIUS_DP = 22f

private fun DrawScope.drawTap(text: TextMeasurer, center: Offset, tap: GameControl.Tap, selected: Boolean, alpha: Float) {
    val r = TAP_RADIUS_DP.dp.toPx()
    val ring = when {
        tap.key == 0 -> EmuColors.Booting
        selected -> EmuColors.Accent
        else -> Color.White
    }
    drawCircle(Color.Black.copy(alpha = 0.6f * alpha), r, center)
    drawCircle(ring.copy(alpha = alpha), r, center, style = Stroke(width = if (selected) 3.dp.toPx() else 1.5.dp.toPx()))
    drawLabel(text, keyLabel(tap.key), center, Color.White.copy(alpha = alpha), 13)
}

private fun DrawScope.drawDpad(
    text: TextMeasurer,
    center: Offset,
    pad: GameControl.Dpad,
    radius: Float,
    selected: Boolean,
    alpha: Float,
) {
    val ring = if (selected) EmuColors.Accent else Color.White
    drawCircle(Color.Black.copy(alpha = 0.35f * alpha), radius, center)
    drawCircle(ring.copy(alpha = alpha), radius, center, style = Stroke(width = if (selected) 3.dp.toPx() else 1.5.dp.toPx()))
    drawCircle(ring.copy(alpha = 0.6f * alpha), radius * 0.28f, center)
    val inset = radius * 0.68f
    val color = Color.White.copy(alpha = alpha)
    drawLabel(text, keyLabel(pad.up), center + Offset(0f, -inset), color, 13)
    drawLabel(text, keyLabel(pad.down), center + Offset(0f, inset), color, 13)
    drawLabel(text, keyLabel(pad.left), center + Offset(-inset, 0f), color, 13)
    drawLabel(text, keyLabel(pad.right), center + Offset(inset, 0f), color, 13)
}

private fun DrawScope.drawLabel(text: TextMeasurer, label: String, center: Offset, color: Color, sizeSp: Int) {
    val layout = text.measure(label, TextStyle(color = color, fontSize = sizeSp.sp, fontWeight = FontWeight.Bold))
    drawText(layout, topLeft = center - Offset(layout.size.width / 2f, layout.size.height / 2f))
}
