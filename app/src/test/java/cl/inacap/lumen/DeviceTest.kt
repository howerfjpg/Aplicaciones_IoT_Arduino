package cl.inacap.lumen

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DeviceTest {
    @Test fun modesIncludeBoundary() {
        assertTrue(Mode.ABOVE.active(500, 500))
        assertTrue(Mode.BELOW.active(500, 500))
        assertFalse(Mode.ABOVE.active(499, 500))
        assertFalse(Mode.BELOW.active(501, 500))
    }

    @Test fun simulatorConfirmsAndRecovers() {
        val sim = Simulator(1023)
        sim.manual = 720
        assertTrue(sim.apply(700, Mode.ABOVE).led)
        assertFalse(sim.apply(700, Mode.BELOW).led)
        sim.offline = true
        assertTrue(runCatching { sim.read() }.isFailure)
        assertTrue(runCatching { sim.apply(100, Mode.ABOVE) }.isFailure)
        sim.offline = false
        assertEquals(Reading(720, 700, Mode.BELOW, false), sim.read())
        assertTrue(runCatching { sim.apply(1024, Mode.ABOVE) }.isFailure)
    }

    @Test fun jsonUsesStrictTypesAndRanges() {
        val valid = JSONObject().put("light", 1023).put("threshold", 0).put("mode", "above").put("led", true)
        assertEquals(1023, DeviceJson.reading(valid, 1023).light)
        assertTrue(runCatching { DeviceJson.reading(valid, 1022) }.isFailure)
        for ((key, value) in listOf("light" to "1", "threshold" to -1, "mode" to "unknown", "led" to "true")) {
            assertTrue(runCatching { DeviceJson.reading(JSONObject(valid.toString()).put(key, value), 1023) }.isFailure)
        }
        val confirmation = valid.put("ok", true)
        assertTrue(runCatching { DeviceJson.confirmation(confirmation, 1023, 100, Mode.ABOVE) }.isFailure)
    }

    @Test fun configurationRoundTripAndValidation() {
        val config = ConnectionConfig(host = "192.168.1.51", port = 8080, scheme = "http",
            simulated = false, max = 4095, period = 2)
        config.validate()
        assertEquals(config, ConnectionConfig.decode(config.json().toString()))
        assertEquals("http://192.168.1.51:8080${ApiRoutes.STATUS}", config.endpoint(config.status).toString())
        assertTrue(runCatching { config.copy(host = "foo/bar").validate() }.isFailure)
        assertTrue(runCatching { config.copy(config = "/../config").validate() }.isFailure)
        assertTrue(runCatching { config.copy(port = 0, simulated = true, host = "").validate() }.isFailure)
    }

    @Test fun localServerCoversReadsWritesErrorsAndTimeout() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        fun route(path: String, status: Int, body: String, delay: Long = 0) {
            server.createContext(path) { exchange ->
                try {
                    if (delay > 0) Thread.sleep(delay)
                    val bytes = body.toByteArray()
                    exchange.sendResponseHeaders(status, bytes.size.toLong())
                    exchange.responseBody.write(bytes)
                } finally {
                    exchange.close()
                }
            }
        }

        route("/api/status", 200, """{"ok":true,"device":"Arduino simulado"}""")
        route("/api/light", 200, """{"light":620,"threshold":750,"mode":"above","led":false}""")
        route("/invalid", 200, "{")
        route("/error", 503, "{}")
        route("/slow", 200, "{}", 400)
        server.createContext("/api/config") { exchange ->
            try {
                val data = JSONObject(exchange.requestBody.bufferedReader().readText())
                val valid = exchange.requestMethod == "POST" &&
                    data.getInt("threshold") == 500 && data.getString("mode") == "above"
                val bytes = """{"ok":true,"threshold":500,"mode":"above","led":true}""".toByteArray()
                exchange.sendResponseHeaders(if (valid) 200 else 400, bytes.size.toLong())
                exchange.responseBody.write(bytes)
            } finally {
                exchange.close()
            }
        }

        server.start()
        try {
            val config = ConnectionConfig("127.0.0.1", server.address.port, "http")
            val api = ArduinoApi(config, null)
            api.status()
            assertEquals(Reading(620, 750, Mode.ABOVE, false), api.read())
            assertEquals(Confirmation(500, Mode.ABOVE, true), api.apply(500, Mode.ABOVE))
            assertTrue(runCatching { ArduinoApi(config.copy(light = "/invalid"), null).read() }.isFailure)
            assertEquals("HTTP 503", runCatching { ArduinoApi(config.copy(light = "/error"), null).read() }.exceptionOrNull()?.message)
            val slow = ArduinoApi(config.copy(light = "/slow"), null, JsonTransport(100))
            assertTrue(runCatching { slow.read() }.exceptionOrNull() is SocketTimeoutException)
        } finally {
            server.stop(0)
        }
    }
}
