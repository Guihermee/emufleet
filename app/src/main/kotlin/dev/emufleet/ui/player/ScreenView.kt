package dev.emufleet.ui.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import dev.emufleet.core.grpc.Frame
import dev.emufleet.domain.macro.TouchAction
import dev.emufleet.domain.session.DeviceButton
import dev.emufleet.domain.session.InstanceSession
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Draws the emulator screen and turns mouse and keyboard input into touches and key presses.
 *
 * Frames always arrive in the device's natural (portrait) orientation. When Android rotates its
 * display (for example, a landscape game), the frame is rotated here so it looks upright, and
 * pointer positions go through the inverse rotation before being sent back to the device.
 */
@Composable
fun ScreenView(session: InstanceSession, modifier: Modifier = Modifier) {
    val frame by session.frame.collectAsState()
    val rotation by session.rotation.collectAsState()
    val bitmap = remember(frame) { frame?.toImageBitmap() }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }

    Canvas(
        modifier
            .fillMaxSize()
            .focusRequester(focus)
            .focusable()
            .onPreviewKeyEvent { event -> handleKey(session, event) }
            .pointerInput(rotation, session) {
                awaitPointerEventScope {
                    var down = false
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull() ?: continue
                        val geometry = ScreenGeometry(Size(size.width.toFloat(), size.height.toFloat()), session.screenWidth, session.screenHeight, rotation)
                        val point = geometry.toDevice(change.position)
                        when {
                            // Ctrl + mouse wheel = two-finger pinch around the pointer (zoom in games and maps).
                            event.type == PointerEventType.Scroll && event.keyboardModifiers.isCtrlPressed && point != null -> {
                                val dy = change.scrollDelta.y
                                if (dy != 0f) session.pinch(point.x, point.y, zoomIn = dy < 0)
                                change.consume()
                            }
                            event.type == PointerEventType.Press && event.buttons.isPrimaryPressed && point != null -> {
                                focus.requestFocus()
                                down = true
                                session.touch(TouchAction.DOWN, point.x, point.y)
                            }
                            event.type == PointerEventType.Move && down -> {
                                val p = geometry.toDevice(change.position, clamp = true)!!
                                session.touch(TouchAction.MOVE, p.x, p.y)
                            }
                            event.type == PointerEventType.Release && down -> {
                                down = false
                                val p = geometry.toDevice(change.position, clamp = true)!!
                                session.touch(TouchAction.UP, p.x, p.y)
                            }
                        }
                    }
                }
            }
    ) {
        val image = bitmap ?: return@Canvas
        val geometry = ScreenGeometry(size, session.screenWidth, session.screenHeight, rotation)
        val drawWidth = geometry.scale * session.screenWidth
        val drawHeight = geometry.scale * session.screenHeight
        translate(geometry.center.x, geometry.center.y) {
            rotate(degrees = -90f * rotation, pivot = Offset.Zero) {
                drawImage(
                    image = image,
                    dstOffset = IntOffset((-drawWidth / 2).roundToInt(), (-drawHeight / 2).roundToInt()),
                    dstSize = IntSize(drawWidth.roundToInt(), drawHeight.roundToInt()),
                    filterQuality = FilterQuality.Medium,
                )
            }
        }
    }
}

/**
 * Maps between view pixels and device pixels for a screen of [deviceWidth] x [deviceHeight]
 * (natural orientation) shown rotated by [rotation] quarter turns counter-clockwise, centered and
 * scaled to fit [viewSize].
 */
internal class ScreenGeometry(viewSize: Size, private val deviceWidth: Int, private val deviceHeight: Int, private val rotation: Int) {
    private val rotated = rotation % 2 == 1
    private val shownWidth = if (rotated) deviceHeight else deviceWidth
    private val shownHeight = if (rotated) deviceWidth else deviceHeight

    val scale: Float = min(viewSize.width / shownWidth, viewSize.height / shownHeight)
    val center = Offset(viewSize.width / 2, viewSize.height / 2)

    /** Device pixel under [position], or null when it is outside the screen (unless [clamp]). */
    fun toDevice(position: Offset, clamp: Boolean = false): IntOffset? {
        // Vector from the center, in view pixels, undoing the counter-clockwise display rotation.
        var dx = position.x - center.x
        var dy = position.y - center.y
        repeat(rotation % 4) { val t = dx; dx = -dy; dy = t }
        val x = dx / scale + deviceWidth / 2f
        val y = dy / scale + deviceHeight / 2f
        val inside = x in 0f..deviceWidth.toFloat() && y in 0f..deviceHeight.toFloat()
        if (!inside && !clamp) return null
        return IntOffset(x.roundToInt().coerceIn(0, deviceWidth - 1), y.roundToInt().coerceIn(0, deviceHeight - 1))
    }
}

private val SPECIAL_KEYS = mapOf(
    Key.Enter to "Enter", Key.NumPadEnter to "Enter", Key.Backspace to "Backspace", Key.Delete to "Delete",
    Key.Tab to "Tab", Key.DirectionLeft to "ArrowLeft", Key.DirectionRight to "ArrowRight",
    Key.DirectionUp to "ArrowUp", Key.DirectionDown to "ArrowDown", Key.MoveHome to "Home", Key.MoveEnd to "End",
    Key.PageUp to "PageUp", Key.PageDown to "PageDown",
)

/** Keyboard: Esc is Android's Back, special keys are sent by name, printable characters as text. */
private fun handleKey(session: InstanceSession, event: androidx.compose.ui.input.key.KeyEvent): Boolean {
    if (event.type == KeyEventType.KeyDown) {
        if (event.key == Key.Escape) { session.press(DeviceButton.BACK); return true }
        SPECIAL_KEYS[event.key]?.let { session.key(it); return true }
    }
    // Typed characters arrive as AWT KEY_TYPED events, which Compose reports with an unknown type.
    val awt = event.nativeKeyEvent as? java.awt.event.KeyEvent ?: return false
    if (awt.id == java.awt.event.KeyEvent.KEY_TYPED && !event.isCtrlPressed && !event.isAltPressed) {
        val c = awt.keyChar
        if (c != java.awt.event.KeyEvent.CHAR_UNDEFINED && !c.isISOControl()) {
            session.text(c.toString())
            return true
        }
    }
    return false
}

private fun Frame.toImageBitmap(): ImageBitmap =
    Image.makeRaster(ImageInfo(width, height, ColorType.RGBA_8888, ColorAlphaType.UNPREMUL), rgba, width * 4)
        .toComposeImageBitmap()
