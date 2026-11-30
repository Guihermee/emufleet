package dev.emufleet.core.bluestacks

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinGDI
import com.sun.jna.platform.win32.WinNT
import com.sun.jna.ptr.IntByReference
import com.sun.jna.win32.StdCallLibrary
import dev.emufleet.core.emulator.Frame
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/** One instance window found on screen: the player process and what it shows. */
data class InstanceWindow(val pid: Long, val title: String, val width: Int, val height: Int)

/**
 * One BlueStacks 5 window, reached through the Win32 API with JNA.
 *
 * Layout of an instance window (measured on BlueStacks 5.22):
 *
 * ```
 * +----------------+----------------------------------+---+
 * | ads / instance |  Android surface (Qt child window)| s |
 * | panels         |  e.g. 1920x1080                  | i |
 * +----------------+----------------------------------+---+
 * ```
 *
 * - **capture** uses `PrintWindow(PW_RENDERFULLCONTENT)` on the `BlueStacksApp` child, which gives
 *   the Android frame without the window chrome and works even when the window is in the background;
 * - **touch, keyboard and the navigation buttons** do *not* go through this window: BlueStacks reads
 *   input from the guest, so EmuFleet injects it with adb (see
 *   [dev.emufleet.core.bluestacks.BlueStacksTransport]). Posted window messages (`PostMessage`) are
 *   ignored by the Qt surface, and real mouse input would move the user's cursor.
 */
class BlueStacksWindow internal constructor(
    private val top: WinDef.HWND,
    private val surface: WinDef.HWND,
    private val input: WinDef.HWND,
) : AutoCloseable {

    // ---------------------------------------------------------------- discovery

    /** Desktop client size of the Android surface, in physical pixels. */
    fun surfaceSize(): Pair<Int, Int> = clientSize(input)

    /** Desktop client size of the whole window. */
    fun windowSize(): Pair<Int, Int> = clientSize(top)

    fun isAlive(): Boolean = user32.IsWindowVisible(top) && user32.IsWindowVisible(input)

    // ---------------------------------------------------------------- capture

    private var nativeDc: WinNT.HANDLE? = null
    private var nativeBmp: WinNT.HANDLE? = null
    private var nativeOld: WinNT.HANDLE? = null
    private var scaledDc: WinNT.HANDLE? = null
    private var scaledBmp: WinNT.HANDLE? = null
    private var cachedNativeSize = -1L
    private var cachedScaledSize = -1L
    private var scratch: Memory? = null
    private var scratchBytes = 0
    private var sequence = 0

    /**
     * Grabs the current Android frame, scaled to fit [maxWidth] x [maxHeight].
     * Returns null when the window is gone or Windows cannot render it.
     */
    fun capture(maxWidth: Int, maxHeight: Int): Frame? {
        val (nativeW, nativeH) = surfaceSize()
        if (nativeW <= 0 || nativeH <= 0) return null
        val (outW, outH) = fit(nativeW, nativeH, maxWidth, maxHeight)
        if (!ensureCanvas(nativeW, nativeH, outW, outH)) return null

        val src = nativeDc ?: return null
        val dst = scaledDc ?: return null
        val bmp = scaledBmp ?: return null
        if (!user32.PrintWindow(surface, src, PW_RENDERFULLCONTENT)) return null

        // Stretch the native frame into the smaller bitmap with a decent filter.
        gdi.SetStretchBltMode(dst, HALFTONE)
        val previous = gdi.SelectObject(dst, bmp)
        val drawn = gdi.StretchBlt(dst, 0, 0, outW, outH, src, 0, 0, nativeW, nativeH, SRCCOPY)
        gdi.SelectObject(dst, previous)
        if (!drawn) return null

        val size = outW * outH * 4
        val buffer = scratch?.takeIf { scratchBytes >= size }
            ?: Memory(size.toLong()).also { scratch = it; scratchBytes = size }

        val info = WinGDI.BITMAPINFO().apply {
            bmiHeader.biSize = bmiHeader.size()
            bmiHeader.biWidth = outW
            bmiHeader.biHeight = -outH // top-down
            bmiHeader.biPlanes = 1
            bmiHeader.biBitCount = 32
            bmiHeader.biCompression = WinGDI.BI_RGB
        }
        val lines = gdi.GetDIBits(dst, bmp, 0, outH, buffer, info, DIB_RGB_COLORS)
        if (lines <= 0) return null

        // GDI gives BGRA; EmuFleet works with RGBA.
        val bgra = buffer.getByteArray(0L, size)
        val rgba = ByteArray(size)
        var i = 0
        while (i < size) {
            rgba[i] = bgra[i + 2]
            rgba[i + 1] = bgra[i + 1]
            rgba[i + 2] = bgra[i]
            rgba[i + 3] = -1
            i += 4
        }
        return Frame(outW, outH, rgba, sequence++)
    }

    private fun ensureCanvas(nativeW: Int, nativeH: Int, outW: Int, outH: Int): Boolean {
        val nativeKey = (nativeW.toLong() shl 32) or nativeH.toLong()
        if (nativeKey != cachedNativeSize) {
            release(nativeDc, nativeBmp)
            val screenDc = user32.GetDC(null) ?: return false
            val dc = gdi.CreateCompatibleDC(screenDc)
            val bmp = if (dc != null) gdi.CreateCompatibleBitmap(screenDc, nativeW, nativeH) else null
            user32.ReleaseDC(null, screenDc)
            if (dc == null || bmp == null) return false
            nativeOld = gdi.SelectObject(dc, bmp)
            nativeDc = dc
            nativeBmp = bmp
            cachedNativeSize = nativeKey
        }
        val scaledKey = (outW.toLong() shl 32) or outH.toLong()
        if (scaledKey != cachedScaledSize) {
            release(scaledDc, scaledBmp)
            val screenDc = user32.GetDC(null) ?: return false
            val dc = gdi.CreateCompatibleDC(screenDc)
            val bmp = if (dc != null) gdi.CreateCompatibleBitmap(screenDc, outW, outH) else null
            user32.ReleaseDC(null, screenDc)
            if (dc == null || bmp == null) return false
            scaledDc = dc
            scaledBmp = bmp
            cachedScaledSize = scaledKey
        }
        return true
    }

    private fun release(dc: WinNT.HANDLE?, bmp: WinNT.HANDLE?) {
        if (bmp != null) gdi.DeleteObject(bmp)
        if (dc != null) gdi.DeleteDC(dc)
    }

    // ---------------------------------------------------------------- screenshot

    /** Full-resolution PNG of the Android surface. */
    fun screenshotPng(): ByteArray? {
        val (w, h) = surfaceSize()
        val frame = capture(w, h) ?: return null
        val image = BufferedImage(frame.width, frame.height, BufferedImage.TYPE_INT_RGB)
        val pixels = IntArray(frame.width * frame.height)
        var i = 0
        var p = 0
        while (i < pixels.size) {
            val r = frame.rgba[p].toInt() and 0xFF
            val g = frame.rgba[p + 1].toInt() and 0xFF
            val b = frame.rgba[p + 2].toInt() and 0xFF
            pixels[i] = (r shl 16) or (g shl 8) or b
            i++
            p += 4
        }
        image.setRGB(0, 0, frame.width, frame.height, pixels, 0, frame.width)
        return ByteArrayOutputStream().use { out ->
            ImageIO.write(image, "png", out)
            out.toByteArray()
        }
    }

    override fun close() {
        release(nativeDc, nativeBmp)
        release(scaledDc, scaledBmp)
        nativeDc = null; nativeBmp = null; scaledDc = null; scaledBmp = null
        scratch = null
        cachedNativeSize = -1
        cachedScaledSize = -1
    }

    companion object {
        private const val PW_RENDERFULLCONTENT = 2

        private const val HALFTONE = 4
        private const val SRCCOPY = 0x00CC0020
        private const val DIB_RGB_COLORS = 0

        private fun fit(width: Int, height: Int, maxWidth: Int, maxHeight: Int): Pair<Int, Int> {
            if (width <= maxWidth && height <= maxHeight) return width to height
            val scale = minOf(maxWidth.toDouble() / width, maxHeight.toDouble() / height)
            return (width * scale).toInt().coerceAtLeast(1) to (height * scale).toInt().coerceAtLeast(1)
        }

        private fun clientSize(hwnd: WinDef.HWND): Pair<Int, Int> {
            val rect = WinDef.RECT()
            if (!user32.GetClientRect(hwnd, rect)) return 0 to 0
            return (rect.right - rect.left) to (rect.bottom - rect.top)
        }

        private fun className(hwnd: WinDef.HWND): String {
            val buffer = CharArray(256)
            // `user32` only exports GetClassNameA/W; the plain name would fail inside the enum callback.
            val length = user32.GetClassNameW(hwnd, buffer, buffer.size)
            return if (length <= 0) "" else String(buffer, 0, length)
        }

        private fun windowTitle(hwnd: WinDef.HWND): String {
            val buffer = CharArray(512)
            val length = user32.GetWindowTextW(hwnd, buffer, buffer.size)
            return if (length <= 0) "" else String(buffer, 0, length)
        }

        /**
         * Every visible instance window on screen, one per running player. BlueStacks names the
         * window after the instance's display name, which is how the fleet tells them apart.
         */
        fun instanceWindows(): List<InstanceWindow> {
            val found = mutableListOf<InstanceWindow>()
            user32.EnumWindows(object : User32Api.WNDENUMPROC {
                override fun callback(hwnd: WinDef.HWND?, data: Pointer?): Boolean {
                    val top = hwnd ?: return true
                    if (!user32.IsWindowVisible(top) || !isInstanceFrame(top)) return true
                    val surface = surfaceChild(top) ?: return true
                    val (width, height) = clientSize(surface)
                    found += InstanceWindow(windowPid(top), windowTitle(top), width, height)
                    return true
                }
            }, null)
            return found
        }

        private fun isInstanceFrame(hwnd: WinDef.HWND): Boolean {
            val name = className(hwnd)
            return name.startsWith("Qt") && name.endsWith("QWindowIcon")
        }

        /** The `BlueStacksApp` child that draws the Android surface, if this is an instance window. */
        private fun surfaceChild(top: WinDef.HWND): WinDef.HWND? {
            var surface: WinDef.HWND? = null
            user32.EnumChildWindows(top, object : User32Api.WNDENUMPROC {
                override fun callback(hwnd: WinDef.HWND?, data: Pointer?): Boolean {
                    if (hwnd != null && surface == null && className(hwnd) == "BlueStacksApp") surface = hwnd
                    return true
                }
            }, null)
            return surface
        }

        /** Finds the window of the BlueStacks instance running in [pid]. */
        fun find(pid: Long): BlueStacksWindow? {
            val tops = mutableListOf<WinDef.HWND>()
            user32.EnumWindows(object : User32Api.WNDENUMPROC {
                override fun callback(hwnd: WinDef.HWND?, data: Pointer?): Boolean {
                    if (hwnd != null && windowPid(hwnd) == pid && isInstanceFrame(hwnd)) tops += hwnd
                    return true
                }
            }, null)

            for (top in tops) {
                val surface = surfaceChild(top) ?: continue
                val surfaceSize = clientSize(surface)
                val qt = childrenOf(top).firstOrNull {
                    className(it).startsWith("Qt") && clientSize(it) == surfaceSize
                } ?: childrenOf(top).firstOrNull { className(it).startsWith("Qt") } ?: surface
                return BlueStacksWindow(top, surface, qt)
            }
            // No BlueStacksApp child: fall back to the Qt window itself (older layouts).
            return tops.firstOrNull { className(it).startsWith("Qt") }?.let { top ->
                BlueStacksWindow(top, top, top)
            }
        }

        private fun childrenOf(top: WinDef.HWND): List<WinDef.HWND> {
            val children = mutableListOf<WinDef.HWND>()
            user32.EnumChildWindows(top, object : User32Api.WNDENUMPROC {
                override fun callback(hwnd: WinDef.HWND?, data: Pointer?): Boolean {
                    if (hwnd != null) children += hwnd
                    return true
                }
            }, null)
            return children
        }

        private fun windowPid(hwnd: WinDef.HWND): Long {
            val pid = IntByReference()
            user32.GetWindowThreadProcessId(hwnd, pid)
            return pid.value.toLong() and 0xFFFFFFFFL
        }

        private val user32: User32Api by lazy { Native.load("user32", User32Api::class.java) }
        private val gdi: Gdi32Api by lazy { Native.load("gdi32", Gdi32Api::class.java) }
    }
}

/** The subset of `user32.dll` this backend uses. */
interface User32Api : StdCallLibrary {
    fun EnumWindows(callback: WNDENUMPROC, data: Pointer?): Boolean
    fun EnumChildWindows(parent: WinDef.HWND, callback: WNDENUMPROC, data: Pointer?): Boolean
    fun GetClassNameW(hwnd: WinDef.HWND, buffer: CharArray, size: Int): Int
    fun GetWindowTextW(hwnd: WinDef.HWND, buffer: CharArray, size: Int): Int
    fun GetWindowThreadProcessId(hwnd: WinDef.HWND, pid: IntByReference): Int
    fun IsWindowVisible(hwnd: WinDef.HWND): Boolean
    fun GetClientRect(hwnd: WinDef.HWND, rect: WinDef.RECT): Boolean
    fun GetDC(hwnd: WinDef.HWND?): WinNT.HANDLE?
    fun ReleaseDC(hwnd: WinDef.HWND?, dc: WinNT.HANDLE): Int
    fun PrintWindow(hwnd: WinDef.HWND, dc: WinNT.HANDLE, flags: Int): Boolean

    interface WNDENUMPROC : StdCallLibrary.StdCallCallback {
        fun callback(hwnd: WinDef.HWND?, data: Pointer?): Boolean
    }
}

/** The subset of `gdi32.dll` this backend uses. */
interface Gdi32Api : StdCallLibrary {
    fun CreateCompatibleDC(dc: WinNT.HANDLE?): WinNT.HANDLE?
    fun CreateCompatibleBitmap(dc: WinNT.HANDLE?, width: Int, height: Int): WinNT.HANDLE?
    fun SelectObject(dc: WinNT.HANDLE, obj: WinNT.HANDLE?): WinNT.HANDLE?
    fun DeleteObject(obj: WinNT.HANDLE?): Boolean
    fun DeleteDC(dc: WinNT.HANDLE?): Boolean
    fun SetStretchBltMode(dc: WinNT.HANDLE, mode: Int): Int
    fun StretchBlt(
        dst: WinNT.HANDLE, x: Int, y: Int, w: Int, h: Int,
        src: WinNT.HANDLE, sx: Int, sy: Int, sw: Int, sh: Int, rop: Int,
    ): Boolean
    fun GetDIBits(
        dc: WinNT.HANDLE, bmp: WinNT.HANDLE, start: Int, lines: Int,
        bits: Pointer, info: WinGDI.BITMAPINFO, usage: Int,
    ): Int
}
