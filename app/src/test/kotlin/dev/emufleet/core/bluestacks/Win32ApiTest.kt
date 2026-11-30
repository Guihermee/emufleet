package dev.emufleet.core.bluestacks

import com.sun.jna.NativeLibrary
import com.sun.jna.Platform
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Guards the Win32 bindings: JNA gives the exact name of the method to `GetProcAddress`, and a
 * misspelled export (for example `GetClassName`, which `user32` only exports as `…A`/`…W`) is only
 * noticed when the function is called — inside an `EnumWindows` callback that error is swallowed and
 * the enumeration silently returns nothing.
 */
class Win32ApiTest {
    @Test
    fun `every user32 function the backend declares exists`() {
        assumeTrue("Windows only", Platform.isWindows())

        val missing = missingExports(User32Api::class.java, "user32")
        assertTrue(missing.isEmpty(), "user32 has no export named $missing")
    }

    @Test
    fun `every gdi32 function the backend declares exists`() {
        assumeTrue("Windows only", Platform.isWindows())

        val missing = missingExports(Gdi32Api::class.java, "gdi32")
        assertTrue(missing.isEmpty(), "gdi32 has no export named $missing")
    }

    private fun missingExports(api: Class<*>, library: String): List<String> {
        val native = NativeLibrary.getInstance(library)
        return api.methods
            .filter { it.declaringClass == api }
            .map { it.name }
            .distinct()
            .filter { name -> runCatching { native.getFunction(name) }.isFailure }
    }
}
