package com.example.cardrecognition.card

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * Cầu nối tới CardAgent (--dev) trên PC để chạy Android Emulator với Java Card Simulator (jcsw.exe).
 * CardAgent giữ kết nối socket liên tục tới simulator trong suốt phiên nên giữ được sessionMk (PIN).
 */
class SimulatorBridgeTransport(
    private val httpClient: OkHttpClient,
    private val ioDispatcher: CoroutineDispatcher,
    var agentBaseUrl: String = DEFAULT_AGENT_URL
) : CardTransport {

    override suspend fun open() {
        postJson("/dev/session/open", JSONObject())
    }

    override suspend fun transmit(command: ByteArray): ByteArray {
        val res = postJson("/dev/session/apdu", JSONObject().put("apdu", HexUtil.encode(command)))
        return HexUtil.decode(res.getString("response"))
    }

    override suspend fun close() {
        runCatching { postJson("/dev/session/close", JSONObject()) }
    }

    private suspend fun postJson(path: String, body: JSONObject): JSONObject = withContext(ioDispatcher) {
        val base = agentBaseUrl.trimEnd('/')
        val req = Request.Builder()
            .url("$base$path")
            .post(body.toString().toRequestBody(JSON_MEDIA))
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            val json = if (text.isNotBlank()) JSONObject(text) else JSONObject()
            if (!resp.isSuccessful) {
                val msg = json.optString("error").ifBlank { "Lỗi Card Agent (HTTP ${resp.code})" }
                throw IllegalStateException(msg)
            }
            json
        }
    }

    companion object {
        const val DEFAULT_AGENT_URL = "http://127.0.0.1:8765"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}
