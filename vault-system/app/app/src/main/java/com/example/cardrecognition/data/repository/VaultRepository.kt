package com.example.cardrecognition.data.repository

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.nfc.Tag
import android.util.Base64
import com.example.cardrecognition.card.BackupFile
import com.example.cardrecognition.card.BackupRecord
import com.example.cardrecognition.card.CardProfile
import com.example.cardrecognition.card.CardState
import com.example.cardrecognition.card.CardStatus
import com.example.cardrecognition.card.ConnectionMode
import com.example.cardrecognition.card.EntryGroup
import com.example.cardrecognition.card.HexUtil
import com.example.cardrecognition.card.NfcIsoDepTransport
import com.example.cardrecognition.card.SimulatorBridgeTransport
import com.example.cardrecognition.card.VaultCardClient
import com.example.cardrecognition.card.VaultCardException
import com.example.cardrecognition.card.VaultEntryMeta
import com.example.cardrecognition.data.remote.ApiException
import com.example.cardrecognition.data.remote.VaultApiClient
import com.example.cardrecognition.data.remote.VerifyOutcome
import com.example.cardrecognition.di.IoDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import javax.inject.Inject
import javax.inject.Singleton

data class CardSessionState(
    val mode: ConnectionMode = ConnectionMode.SIMULATOR,
    val serverUrl: String = VaultApiClient.DEFAULT_SERVER_URL,
    val agentUrl: String = SimulatorBridgeTransport.DEFAULT_AGENT_URL,
    val connected: Boolean = false,
    val status: CardStatus? = null,
    val ownerName: String = "",
    val cardToken: String? = null,
    val pinUnlocked: Boolean = false,
    val pendingNotice: String? = null
)

sealed interface ConnectResult {
    data object ReadyForPin : ConnectResult
    data object NeedPukUnblock : ConnectResult
    data class Blocked(val title: String, val detail: String) : ConnectResult
}

@Singleton
class VaultRepository @Inject constructor(
    private val simulatorTransport: SimulatorBridgeTransport,
    private val nfcTransport: NfcIsoDepTransport,
    private val api: VaultApiClient,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {
    private val cardMutex = Mutex()
    private var activeClient: VaultCardClient? = null

    private val _session = MutableStateFlow(CardSessionState())
    val session: StateFlow<CardSessionState> = _session.asStateFlow()

    fun updateSettings(mode: ConnectionMode, serverUrl: String, agentUrl: String) {
        val cleanServer = serverUrl.trim().ifBlank { VaultApiClient.DEFAULT_SERVER_URL }
        val cleanAgent = agentUrl.trim().ifBlank { SimulatorBridgeTransport.DEFAULT_AGENT_URL }
        api.serverBaseUrl = cleanServer
        simulatorTransport.agentBaseUrl = cleanAgent
        _session.value = _session.value.copy(
            mode = mode,
            serverUrl = cleanServer,
            agentUrl = cleanAgent
        )
    }

    fun attachNfcTag(tag: Tag) {
        nfcTransport.attachTag(tag)
    }

    suspend fun connectAndVerify(mode: ConnectionMode = _session.value.mode): ConnectResult = cardMutex.withLock {
        closeQuietly()
        val transport = when (mode) {
            ConnectionMode.SIMULATOR -> simulatorTransport
            ConnectionMode.NFC -> nfcTransport
        }
        val client = VaultCardClient(transport)
        var keepOpen = false
        try {
            var status = client.openAndSelect()
            activeClient = client

            when (status.state) {
                CardState.UNISSUED -> {
                    _session.value = _session.value.copy(
                        mode = mode,
                        connected = true,
                        status = status,
                        pinUnlocked = false,
                        cardToken = null
                    )
                    return ConnectResult.Blocked(
                        "Thẻ trắng (chưa phát hành)",
                        "Hãy phát hành thẻ trên Web quản trị trước khi sử dụng."
                    )
                }
                CardState.REVOKED, CardState.DISABLED -> {
                    _session.value = _session.value.copy(
                        mode = mode,
                        connected = true,
                        status = status,
                        pinUnlocked = false,
                        cardToken = null
                    )
                    return ConnectResult.Blocked(
                        "Thẻ ${status.state.label.lowercase()}",
                        "Thẻ ${status.cardId} không còn hiệu lực sử dụng."
                    )
                }
                else -> Unit
            }

            // Bước xác thực RSA challenge-response với Vault Server
            val challengeHex = api.requestChallenge(status.cardId)
            val signature = client.authenticateRsa(HexUtil.decode(challengeHex))
            val outcome = api.verifyCard(status.cardId, challengeHex, HexUtil.encode(signature))

            when (outcome) {
                is VerifyOutcome.Blocked -> {
                    var syncNote: String? = null
                    if (outcome.pendingAction != "NONE" && outcome.pendingToken != null) {
                        status = syncPendingAction(client, status.cardId, outcome.pendingToken, outcome.pendingAction)
                        syncNote = "Đã đồng bộ lệnh ${outcome.pendingAction} từ quản trị viên xuống thẻ."
                    }
                    _session.value = _session.value.copy(
                        mode = mode,
                        connected = true,
                        status = status,
                        cardToken = null,
                        pinUnlocked = false,
                        pendingNotice = syncNote
                    )
                    return ConnectResult.Blocked(
                        if (outcome.code == "CARD_REVOKED") "Thẻ đã bị thu hồi" else "Thẻ đang bị khoá",
                        listOfNotNull(outcome.message, syncNote).joinToString("\n")
                    )
                }
                is VerifyOutcome.Active -> {
                    var syncNote: String? = null
                    if (outcome.pendingAction != "NONE") {
                        status = syncPendingAction(client, status.cardId, outcome.token, outcome.pendingAction)
                        syncNote = "Đã đồng bộ thao tác ${outcome.pendingAction} lên thẻ."
                    }
                    _session.value = _session.value.copy(
                        mode = mode,
                        connected = true,
                        status = status,
                        ownerName = outcome.ownerName,
                        cardToken = outcome.token,
                        pinUnlocked = false,
                        pendingNotice = syncNote
                    )
                    keepOpen = true
                    return when (status.state) {
                        CardState.PIN_BLOCKED -> ConnectResult.NeedPukUnblock
                        CardState.ACTIVE -> ConnectResult.ReadyForPin
                        CardState.PUK_BLOCKED -> {
                            // Thẻ vẫn ký RSA được nên đến được đây: báo trạng thái để admin thấy trên web.
                            keepOpen = false
                            syncStateQuietly(CardState.PUK_BLOCKED)
                            ConnectResult.Blocked(
                                "Thẻ đang khoá PUK",
                                "Đã nhập sai PUK 5 lần. Hãy mang thẻ và giấy tờ tuỳ thân tới quầy để quản trị viên " +
                                    "đặt lại PIN và PUK. Dữ liệu trên thẻ vẫn còn nguyên."
                            )
                        }
                        else -> {
                            keepOpen = false
                            ConnectResult.Blocked(
                                "Không thể mở thẻ",
                                "Trạng thái thẻ hiện tại: ${status.state.label}"
                            )
                        }
                    }
                }
            }
        } catch (e: ApiException) {
            keepOpen = false
            val title = if (e.code == "BAD_SIGNATURE") "Cảnh báo thẻ giả" else "Lỗi xác thực server"
            return ConnectResult.Blocked(title, e.message)
        } finally {
            if (!keepOpen) {
                closeQuietly()
            }
        }
    }

    private suspend fun syncPendingAction(
        client: VaultCardClient,
        cardId: String,
        token: String,
        expectedAction: String
    ): CardStatus {
        val adminChallenge = client.adminChallenge()
        val resp = api.getPendingResponse(cardId, token, HexUtil.encode(adminChallenge))
        client.adminAuth(HexUtil.decode(resp.responseHex), resp.scope)
        when (resp.action) {
            "LOCK" -> client.adminLock(true)
            "UNLOCK" -> client.adminLock(false)
            "REVOKE" -> client.revoke()
            else -> throw IllegalStateException("Thao tác chờ không hợp lệ: ${resp.action}")
        }
        val updated = client.getStatus()
        api.markPendingDone(cardId, token, resp.action, updated.state.serverName)
        return updated
    }

    suspend fun verifyPin(pin: String): CardStatus = cardMutex.withLock {
        val client = requireClient()
        val resp = client.verifyPin(pin)
        if (resp.isOk) {
            val st = client.getStatus()
            _session.value = _session.value.copy(status = st, pinUnlocked = true)
            postLogQuietly("LOGIN", true, "Mở khoá thẻ trên app")
            return st
        }
        val st = runCatching { client.getStatus() }.getOrElse { _session.value.status }
        _session.value = _session.value.copy(status = st, pinUnlocked = false)
        if (resp.sw == 0x6983) {
            postLogQuietly("PIN_BLOCKED", false, "Nhập sai PIN 3 lần")
            syncStateQuietly(CardState.PIN_BLOCKED)
        } else if ((resp.sw and 0xFFF0) == 0x63C0) {
            postLogQuietly("PIN_FAIL", false, "Còn ${resp.sw and 0x0F} lần thử")
        }
        throw VaultCardException.fromSw(resp.sw, "Xác thực PIN")
    }

    suspend fun unblockPuk(puk: String, newPin: String): CardStatus = cardMutex.withLock {
        val client = requireClient()
        val resp = client.unblockPuk(puk, newPin)
        if (resp.isOk) {
            val st = client.getStatus()
            _session.value = _session.value.copy(status = st, pinUnlocked = false)
            syncStateQuietly(st.state)
            postLogQuietly("PUK_UNBLOCK", true, "Mở khoá PIN bằng PUK")
            return st
        }
        val st = runCatching { client.getStatus() }.getOrElse { _session.value.status }
        _session.value = _session.value.copy(status = st, pinUnlocked = false)
        if (resp.sw == 0x6983) {
            // Applet mới chuyển sang Khoá PUK (admin khôi phục được); applet cũ chuyển sang Vô hiệu.
            if (st?.state == CardState.DISABLED) {
                syncStateQuietly(CardState.DISABLED)
                postLogQuietly("CARD_DISABLED", false, "Sai PUK 5 lần - vô hiệu vĩnh viễn")
            } else {
                syncStateQuietly(CardState.PUK_BLOCKED)
                postLogQuietly("PUK_BLOCKED", false, "Sai PUK 5 lần - chờ quản trị viên khôi phục")
            }
        }
        throw VaultCardException.fromSw(resp.sw, "Mở khoá PUK")
    }

    suspend fun changePin(oldPin: String, newPin: String) = cardMutex.withLock {
        val client = requireClient()
        val resp = client.changePin(oldPin, newPin)
        if (resp.isOk) {
            val st = client.getStatus()
            _session.value = _session.value.copy(status = st, pinUnlocked = true)
            postLogQuietly("CHANGE_PIN", true, "Đổi mã PIN")
            return@withLock
        }
        val st = runCatching { client.getStatus() }.getOrElse { _session.value.status }
        _session.value = _session.value.copy(status = st)
        if (resp.sw == 0x6983) {
            _session.value = _session.value.copy(pinUnlocked = false)
            syncStateQuietly(CardState.PIN_BLOCKED)
            postLogQuietly("PIN_BLOCKED", false, "Sai PIN cũ quá 3 lần khi đổi PIN")
        }
        throw VaultCardException.fromSw(resp.sw, "Đổi PIN")
    }

    suspend fun loadEntries(group: EntryGroup? = null, keyword: String = ""): List<VaultEntryMeta> =
        cardMutex.withLock {
            val client = requireClient()
            val slots = if (group == null && keyword.isBlank()) {
                client.listSlots()
            } else {
                client.search(group, keyword)
            }
            slots.map { slot -> client.getMeta(slot) }
        }

    suspend fun readPassword(entry: VaultEntryMeta): String? = cardMutex.withLock {
        val pw = requireClient().getPassword(entry.slot)
        postLogQuietly("VIEW_PASSWORD", true, entry.service)
        pw
    }

    suspend fun logCopyPassword(serviceName: String) {
        postLogQuietly("COPY_PASSWORD", true, serviceName)
    }

    suspend fun saveEntry(existingSlot: Int?, meta: VaultEntryMeta, password: String): Int =
        cardMutex.withLock {
            val client = requireClient()
            if (existingSlot == null) {
                val slot = client.addEntry(meta, password)
                postLogQuietly("ADD_ENTRY", true, meta.service)
                slot
            } else {
                client.updateMeta(existingSlot, meta)
                if (password.isNotEmpty()) {
                    client.setPassword(existingSlot, password)
                }
                postLogQuietly("EDIT_ENTRY", true, meta.service)
                existingSlot
            }
        }

    suspend fun deleteEntry(entry: VaultEntryMeta) = cardMutex.withLock {
        requireClient().deleteEntry(entry.slot)
        postLogQuietly("DELETE_ENTRY", true, entry.service)
    }

    suspend fun generatePassword(length: Int, flags: Int): String = cardMutex.withLock {
        requireClient().genPassword(length, flags)
    }

    suspend fun loadProfileAndAvatar(): Pair<CardProfile, ByteArray> = cardMutex.withLock {
        val client = requireClient()
        val profile = client.getProfile()
        val avatar = runCatching { client.readAvatar() }.getOrElse { ByteArray(0) }
        profile to avatar
    }

    suspend fun saveProfile(profile: CardProfile) = cardMutex.withLock {
        requireClient().setProfile(profile)
    }

    suspend fun saveAvatarFromImageBytes(rawBytes: ByteArray): ByteArray = withContext(ioDispatcher) {
        val compressed = compressAvatarJpeg(rawBytes)
        cardMutex.withLock {
            requireClient().writeAvatar(compressed)
        }
        compressed
    }

    suspend fun listBackups(): List<BackupRecord> {
        val token = _session.value.cardToken ?: throw IllegalStateException("Chưa xác thực thẻ với server")
        return api.listBackups(token)
    }

    suspend fun createBackup(passphrase: String): Long = cardMutex.withLock {
        val token = _session.value.cardToken ?: throw IllegalStateException("Chưa xác thực thẻ với server")
        val backup = requireClient().backup(passphrase)
        val b64 = Base64.encodeToString(backup.toBytes(), Base64.NO_WRAP)
        api.uploadBackup(token, b64)
    }

    suspend fun restoreBackup(backupId: Long, passphrase: String) = cardMutex.withLock {
        val token = _session.value.cardToken ?: throw IllegalStateException("Chưa xác thực thẻ với server")
        val b64 = api.downloadBackupBase64(token, backupId)
        val file = BackupFile.parse(Base64.decode(b64, Base64.DEFAULT))
        requireClient().restore(passphrase, file)
        postLogQuietly("RESTORE", true, "Khôi phục ${file.entries.size} bản ghi")
    }

    suspend fun logoutAndDisconnect() = cardMutex.withLock {
        if (_session.value.pinUnlocked) {
            runCatching { activeClient?.logout() }
            postLogQuietly("LOGOUT", true, "Đăng xuất trên app")
        }
        closeQuietly()
        _session.value = _session.value.copy(
            connected = false,
            status = null,
            ownerName = "",
            cardToken = null,
            pinUnlocked = false,
            pendingNotice = null
        )
    }

    private fun requireClient(): VaultCardClient =
        activeClient ?: throw IllegalStateException("Chưa kết nối với thẻ")

    private suspend fun closeQuietly() {
        runCatching { activeClient?.close() }
        activeClient = null
    }

    private suspend fun postLogQuietly(action: String, ok: Boolean, detail: String) {
        val token = _session.value.cardToken ?: return
        runCatching { api.postLog(token, action, ok, detail) }
    }

    private suspend fun syncStateQuietly(state: CardState) {
        val token = _session.value.cardToken ?: return
        runCatching { api.updateCardState(token, state.serverName) }
    }

    private fun compressAvatarJpeg(rawBytes: ByteArray): ByteArray {
        val src = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size)
            ?: throw IllegalArgumentException("Không đọc được file ảnh")
        val size = minOf(src.width, src.height)
        val x = (src.width - size) / 2
        val y = (src.height - size) / 2
        val cropped = Bitmap.createBitmap(src, x, y, size, size)
        val scaled = Bitmap.createScaledBitmap(cropped, 64, 64, true)
        try {
            var q = 85
            while (q >= 20) {
                val out = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, q, out)
                val bytes = out.toByteArray()
                if (bytes.size <= 3072) return bytes
                q -= 10
            }
            throw IllegalArgumentException("Ảnh quá chi tiết, không nén được xuống ≤ 3 KB")
        } finally {
            if (cropped !== src) cropped.recycle()
            if (scaled !== cropped) scaled.recycle()
            src.recycle()
        }
    }
}
