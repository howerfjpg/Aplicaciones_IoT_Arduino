package cl.inacap.lumen

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI


// ***Aplicaciones IoT - Pedro Vásquez, Jonathan Sepúlveda, Jean Marco

object ApiRoutes {
    const val STATUS = "/api/status"
    const val LIGHT = "/api/light"
    const val CONFIG = "/api/config"
}

enum class Mode(val wire: String, val label: String) {
    ABOVE("above", "Igual o superior"), BELOW("below", "Igual o inferior");

    fun active(light: Int, threshold: Int) = when (this) {
        ABOVE -> light >= threshold
        BELOW -> light <= threshold
    }

    companion object {
        fun parse(value: Any) = entries.firstOrNull { it.wire == value }
            ?: throw IOException("Modo inválido")
    }
}

data class Reading(val light: Int, val threshold: Int, val mode: Mode, val led: Boolean)
data class Confirmation(val threshold: Int, val mode: Mode, val led: Boolean)

data class ConnectionConfig(
    val host: String = "",
    val port: Int = 443,
    val scheme: String = "https",
    val status: String = ApiRoutes.STATUS,
    val light: String = ApiRoutes.LIGHT,
    val config: String = ApiRoutes.CONFIG,
    val period: Int = 1,
    val max: Int = 1023,
    val simulated: Boolean = true
) {
    fun endpoint(path: String): URI {
        val dns = host.matches(Regex("[A-Za-z0-9.-]+"))
        val ipv6 = host.matches(Regex("\\[[A-Fa-f0-9:.]+\\]"))
        require(dns || ipv6)
        require(scheme in listOf("http", "https") && port in 1..65535)
        require(path.matches(Regex("/[A-Za-z0-9/_-]+")))
        return URI(scheme, null, host, port, path, null, null).also {
            require(it.host != null && it.rawPath == path)
        }
    }

    fun validate() {
        require(period in 1..60 && max in 1..65535 && port in 1..65535)
        require(scheme in listOf("http", "https"))
        listOf(status, light, config).forEach { path ->
            require(path.matches(Regex("/[A-Za-z0-9/_-]+")))
            if (!simulated || host.isNotBlank()) endpoint(path)
        }
    }

    fun json(): JSONObject = JSONObject().put("host", host).put("port", port).put("scheme", scheme)
        .put("period", period).put("max", max).put("simulated", simulated)

    companion object {
        fun decode(raw: String): ConnectionConfig {
            val j = JSONObject(raw)
            val d = ConnectionConfig()
            return ConnectionConfig(
                host = j.optString("host"),
                port = j.optInt("port", d.port),
                scheme = j.optString("scheme", d.scheme),
                status = ApiRoutes.STATUS,
                light = ApiRoutes.LIGHT,
                config = ApiRoutes.CONFIG,
                period = j.optInt("period", d.period),
                max = j.optInt("max", d.max),
                simulated = j.optBoolean("simulated", true)
            )
        }
    }
}

object DeviceJson {
    private fun integer(j: JSONObject, key: String, max: Int): Int =
        (j.get(key) as? Int)?.takeIf { it in 0..max } ?: throw IOException("Valor fuera de rango")

    private fun bool(j: JSONObject, key: String): Boolean =
        j.get(key) as? Boolean ?: throw IOException("Indicador inválido")

    fun reading(j: JSONObject, max: Int) = Reading(integer(j, "light", max),
        integer(j, "threshold", max), Mode.parse(j.get("mode")), bool(j, "led"))

    fun confirmation(j: JSONObject, max: Int, threshold: Int, mode: Mode): Confirmation {
        val reply = Confirmation(integer(j, "threshold", max), Mode.parse(j.get("mode")), bool(j, "led"))
        if (!bool(j, "ok") || reply.threshold != threshold || reply.mode != mode) {
            throw IOException("Configuración sin confirmar")
        }
        return reply
    }

    fun status(j: JSONObject) = bool(j, "ok") && !(j.get("device") as? String).isNullOrBlank()
}

class JsonTransport(private val timeout: Int = 3500) {
    fun request(uri: URI, body: JSONObject? = null, token: String? = null): JSONObject {
        val c = uri.toURL().openConnection() as HttpURLConnection
        try {
            c.instanceFollowRedirects = false
            c.connectTimeout = timeout
            c.readTimeout = timeout
            c.useCaches = false
            c.setRequestProperty("Accept", "application/json")
            if (uri.scheme == "https" && token != null) c.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                val bytes = body.toString().toByteArray(Charsets.UTF_8)
                c.requestMethod = "POST"
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                c.setFixedLengthStreamingMode(bytes.size)
                c.doOutput = true
                c.outputStream.use { it.write(bytes) }
            }
            if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val buffer = CharArray(4097)
                var used = 0
                while (used < buffer.size) {
                    val count = reader.read(buffer, used, buffer.size - used)
                    if (count < 0) break
                    used += count
                }
                if (used == buffer.size) throw IOException("Respuesta demasiado extensa")
                JSONObject(String(buffer, 0, used))
            }
        } finally {
            c.disconnect()
        }
    }
}

interface LightDevice {
    fun read(): Reading
    fun status()
    fun apply(threshold: Int, mode: Mode): Confirmation
}

class ArduinoApi(
    private val connection: ConnectionConfig,
    private val token: String?,
    private val transport: JsonTransport = JsonTransport()
) : LightDevice {
    override fun read() = DeviceJson.reading(
        transport.request(connection.endpoint(connection.light), token = token), connection.max)

    override fun status() {
        if (!DeviceJson.status(transport.request(connection.endpoint(connection.status), token = token))) {
            throw IOException("Dispositivo no disponible")
        }
    }

    override fun apply(threshold: Int, mode: Mode): Confirmation {
        require(threshold in 0..connection.max)
        check(connection.scheme != "https" || !token.isNullOrBlank())
        val body = JSONObject().put("threshold", threshold).put("mode", mode.wire)
        return DeviceJson.confirmation(
            transport.request(connection.endpoint(connection.config), body, token), connection.max, threshold, mode)
    }
}

class Simulator(private val max: Int) : LightDevice {
    @Volatile var offline = false
    @Volatile var manual: Int? = null
    private var threshold = (max * .7).toInt()
    private var mode = Mode.BELOW

    private fun light() = manual ?: ((.5 + .42 * kotlin.math.sin(System.currentTimeMillis() / 6500.0)) * max).toInt()

    override fun status() {
        if (offline) throw IOException("Simulación sin conexión")
    }

    @Synchronized override fun read(): Reading {
        status()
        val value = light()
        return Reading(value, threshold, mode, mode.active(value, threshold))
    }

    @Synchronized override fun apply(threshold: Int, mode: Mode): Confirmation {
        status()
        require(threshold in 0..max)
        this.threshold = threshold
        this.mode = mode
        return Confirmation(threshold, mode, mode.active(light(), threshold))
    }
}
