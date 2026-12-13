package com.example.cardrecognition.data.remote

import com.example.cardrecognition.card.BackupRecord
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

sealed interface VerifyOutcome {
    data class Active(
        val token: String,
        val ownerName: String,
        val pendingAction: String
    ) : VerifyOutcome

    data class Blocked(
        val code: String,
        val message: String,
        val pendingAction: String,
        val pendingToken: String?
    ) : VerifyOutcome
}

data class PendingResponse(
    val action: String,
    /** Phạm vi quyền admin (P1 của ADMIN_AUTH) mà phản hồi được tính cho. */
    val scope: Int,
    val responseHex: String
)

/** Phạm vi quyền admin ứng với thao tác chờ, khớp ADMIN_SCOPE_xxx của applet và pendingScopes của server. */
fun scopeForAction(action: String): Int = when (action) {
    "LOCK" -> 1
    "UNLOCK" -> 2
    "REVOKE" -> 3
    else -> throw IllegalStateException("Thao tác chờ không hợp lệ: $action")
}

class ApiException(
    val status: Int,
    val code: String,
    override val message: String
) : Exception(message)

class VaultApiClient(
    private val httpClient: OkHttpClient,
    private val ioDispatcher: CoroutineDispatcher,
    var serverBaseUrl: String = DEFAULT_SERVER_URL
) {
    suspend fun requestChallenge(cardId: String): String {
        val res = request(
            method = "POST",
            path = "/api/auth/challenge",
            body = JSONObject().put("cardId", cardId)
        )
        return res.getString("challenge")
    }

    suspend fun verifyCard(cardId: String, challengeHex: String, signatureHex: String): VerifyOutcome =
        withContext(ioDispatcher) {
            val body = JSONObject()
                .put("cardId", cardId)
                .put("challenge", challengeHex)
                .put("signature", signatureHex)
            val req = Request.Builder()
                .url("${serverBaseUrl.trimEnd('/')}/api/auth/verify")
                .post(body.toString().toRequestBody(JSON_MEDIA))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                val json = if (text.isNotBlank()) JSONObject(text) else JSONObject()
                if (resp.isSuccessful) {
                    val card = json.optJSONObject("card")
                    VerifyOutcome.Active(
                        token = json.getString("token"),
                        ownerName = card?.optString("ownerName").orEmpty(),
                        pendingAction = json.optString("pendingAction", "NONE")
                    )
                } else {
                    val code = json.optString("code", "AUTH_ERROR")
                    val msg = json.optString("error").ifBlank { "Lỗi xác thực (HTTP ${resp.code})" }
                    if (resp.code == 403 && (code == "CARD_LOCKED" || code == "CARD_REVOKED")) {
                        VerifyOutcome.Blocked(
                            code = code,
                            message = msg,
                            pendingAction = json.optString("pendingAction", "NONE"),
                            pendingToken = json.optString("token").takeIf { it.isNotBlank() }
                        )
                    } else {
                        throw ApiException(resp.code, code, msg)
                    }
                }
            }
        }

    suspend fun getPendingResponse(cardId: String, token: String, challengeHex: String): PendingResponse {
        val res = request(
            method = "POST",
            path = "/api/cards/$cardId/pending/response",
            token = token,
            body = JSONObject().put("challenge", challengeHex)
        )
        val action = res.getString("action")
        return PendingResponse(
            action = action,
            scope = res.optInt("scope", scopeForAction(action)),
            responseHex = res.getString("response")
        )
    }

    suspend fun markPendingDone(cardId: String, token: String, action: String, cardState: String) {
        request(
            method = "POST",
            path = "/api/cards/$cardId/pending/done",
            token = token,
            body = JSONObject()
                .put("action", action)
                .put("cardState", cardState)
        )
    }

    suspend fun postLog(token: String, action: String, ok: Boolean, detail: String = "") {
        request(
            method = "POST",
            path = "/api/app/logs",
            token = token,
            body = JSONObject()
                .put("action", action)
                .put("result", if (ok) "OK" else "FAIL")
                .put("detail", detail)
        )
    }

    suspend fun updateCardState(token: String, cardState: String) {
        request(
            method = "POST",
            path = "/api/app/state",
            token = token,
            body = JSONObject().put("cardState", cardState)
        )
    }

    suspend fun listBackups(token: String): List<BackupRecord> = withContext(ioDispatcher) {
        val req = Request.Builder()
            .url("${serverBaseUrl.trimEnd('/')}/api/app/backups")
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val json = if (text.isNotBlank()) JSONObject(text) else JSONObject()
                throw ApiException(
                    resp.code,
                    json.optString("code", "ERROR"),
                    json.optString("error").ifBlank { "Lỗi tải danh sách sao lưu (HTTP ${resp.code})" }
                )
            }
            val arr = if (text.isNotBlank()) JSONArray(text) else JSONArray()
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                BackupRecord(
                    id = o.getLong("id"),
                    cardId = o.getString("cardId"),
                    entries = o.getInt("entries"),
                    size = o.getInt("size"),
                    createdAt = o.optString("createdAt")
                )
            }
        }
    }

    suspend fun uploadBackup(token: String, base64Data: String): Long {
        val res = request(
            method = "POST",
            path = "/api/app/backups",
            token = token,
            body = JSONObject().put("data", base64Data)
        )
        return res.getLong("id")
    }

    suspend fun downloadBackupBase64(token: String, backupId: Long): String {
        val res = request(
            method = "GET",
            path = "/api/app/backups/$backupId",
            token = token
        )
        return res.getString("data")
    }

    private suspend fun request(
        method: String,
        path: String,
        token: String? = null,
        body: JSONObject? = null
    ): JSONObject = withContext(ioDispatcher) {
        val builder = Request.Builder().url("${serverBaseUrl.trimEnd('/')}$path")
        if (!token.isNullOrBlank()) {
            builder.header("Authorization", "Bearer $token")
        }
        when (method) {
            "GET" -> builder.get()
            "POST" -> builder.post((body ?: JSONObject()).toString().toRequestBody(JSON_MEDIA))
            else -> error("Unsupported method $method")
        }
        httpClient.newCall(builder.build()).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            val json = if (text.isNotBlank() && text.trimStart().startsWith("{")) JSONObject(text) else JSONObject()
            if (!resp.isSuccessful) {
                val code = json.optString("code", "HTTP_${resp.code}")
                val msg = json.optString("error").ifBlank { "Lỗi kết nối server (HTTP ${resp.code})" }
                throw ApiException(resp.code, code, msg)
            }
            json
        }
    }

    companion object {
        const val DEFAULT_SERVER_URL = "http://127.0.0.1:8080"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}
