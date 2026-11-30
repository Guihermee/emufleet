package dev.emufleet.core.grpc

import dev.emufleet.core.emulator.Finger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Integration check against a real emulator. Skipped unless `EMUFLEET_PROBE_PORT` is set to the
 * console port of a running emulator started with `-grpc <port> -grpc-use-token`.
 */
class EmulatorProbeTest {
    @Test
    fun `streams a frame and accepts input`() = runBlocking {
        val port = System.getenv("EMUFLEET_PROBE_PORT")?.toIntOrNull()
        assumeTrue("EMUFLEET_PROBE_PORT not set", port != null)

        val endpoint = checkNotNull(EmulatorDiscovery.find(port!!)) { "No discovery file for port $port" }
        println("endpoint grpc=${endpoint.grpcPort} token=${endpoint.token != null}")
        EmulatorConnection(endpoint).use { connection ->
            println("png ${withTimeout(10_000) { connection.screenshotPng() }.size} bytes")
            val frame = withTimeout(10_000) { connection.screen(540, 1200).first() }
            println("frame ${frame.width}x${frame.height}, ${frame.rgba.size} bytes")
            assertTrue(frame.rgba.size == frame.width * frame.height * 4)

            connection.touches(listOf(Finger(0, 540, 1200, true)))
            connection.touches(listOf(Finger(0, 540, 1200, false)))
            println("png ${connection.screenshotPng().size} bytes")
        }
    }
}
