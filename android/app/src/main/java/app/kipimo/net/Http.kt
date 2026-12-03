package app.kipimo.net

import app.kipimo.BuildConfig
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class ApiResult(val status: Int, val body: JSONObject?, val error: String?)

/** Minimal JSON-over-HTTPS client on HttpURLConnection. No third-party networking library. Call from a background thread. */
object Http {
    fun call(method: String, path: String, body: JSONObject?, token: String? = null, base: String = BuildConfig.API_BASE): ApiResult {
        var c: HttpURLConnection? = null
        return try {
            c = (URL(base.trimEnd('/') + path).openConnection() as HttpURLConnection).apply {
                requestMethod = method; connectTimeout = 10_000; readTimeout = 20_000; useCaches = false
                setRequestProperty("Accept", "application/json")
                if (token != null) setRequestProperty("Authorization", "Bearer $token")
                if (body != null) { doOutput = true; setRequestProperty("Content-Type", "application/json"); outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) } }
            }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.use { String(it.readBytes(), Charsets.UTF_8) } ?: ""
            val js = try { if (text.isNotBlank()) JSONObject(text) else null } catch (e: Exception) { null }
            ApiResult(code, js, if (code in 200..299) null else (js?.optString("error")?.ifBlank { null } ?: "HTTP $code"))
        } catch (e: Exception) { ApiResult(0, null, "No connection to the server") } finally { c?.disconnect() }
    }
}
