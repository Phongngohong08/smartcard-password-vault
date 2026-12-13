package com.example.cardrecognition.card

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/**
 * Triển khai đầy đủ giao thức APDU của VaultApplet (CLA = 0x80).
 * Tương thích 100% với VaultCard.java của PasswordVault/tester.
 */
class VaultCardClient(
    private val transport: CardTransport
) {
    suspend fun openAndSelect(): CardStatus {
        transport.open()
        requireOk(select(), "SELECT VaultApplet")
        return getStatus()
    }

    suspend fun close() {
        transport.close()
    }

    suspend fun send(
        cla: Int,
        ins: Int,
        p1: Int,
        p2: Int,
        data: ByteArray? = null,
        expectData: Boolean = false
    ): ApduResp {
        val out = ByteArrayOutputStream()
        out.write(cla)
        out.write(ins)
        out.write(p1)
        out.write(p2)
        if (data != null && data.isNotEmpty()) {
            require(data.size <= 255) { "Dữ liệu APDU vượt quá 255 byte (${data.size})" }
            out.write(data.size)
            out.write(data)
        }
        if (expectData) {
            out.write(0x00) // Le = 256
        }
        val raw = transport.transmit(out.toByteArray())
        if (raw.size < 2) {
            throw IllegalStateException("Phản hồi APDU không hợp lệ (${raw.size} byte)")
        }
        val body = raw.copyOfRange(0, raw.size - 2)
        val sw = ((raw[raw.size - 2].toInt() and 0xFF) shl 8) or (raw[raw.size - 1].toInt() and 0xFF)
        return ApduResp(body, sw)
    }

    private suspend fun sendVault(
        ins: Int,
        p1: Int = 0,
        p2: Int = 0,
        data: ByteArray? = null,
        expectData: Boolean = false
    ): ApduResp = send(CLA, ins, p1, p2, data, expectData)

    suspend fun select(): ApduResp = send(0x00, 0xA4, 0x04, 0x00, AID, false)

    suspend fun getStatus(): CardStatus {
        val d = requireOk(sendVault(INS_GET_STATUS, expectData = true), "GET_STATUS").data
        if (d.size < 11) throw IllegalStateException("GET_STATUS trả dữ liệu thiếu")
        val state = CardState.fromCode(d[0].toInt() and 0xFF)
        val cardId = String(d, 1, 8, StandardCharsets.US_ASCII).replace('\u0000', ' ').trim()
        val pinTries = d[9].toInt() and 0xFF
        val pukTries = d[10].toInt() and 0xFF
        return CardStatus(state, cardId, pinTries, pukTries)
    }

    suspend fun verifyPin(pin: String): ApduResp =
        sendVault(INS_VERIFY_PIN, data = pin.toByteArray(StandardCharsets.US_ASCII))

    suspend fun changePin(oldPin: String, newPin: String): ApduResp =
        sendVault(INS_CHANGE_PIN, data = lvAscii(oldPin) + lvAscii(newPin))

    suspend fun unblockPuk(puk: String, newPin: String): ApduResp =
        sendVault(INS_UNBLOCK_PUK, data = lvAscii(puk) + lvAscii(newPin))

    suspend fun logout() {
        runCatching { sendVault(INS_LOGOUT) }
    }

    suspend fun authenticateRsa(challenge: ByteArray): ByteArray {
        requireOk(sendVault(INS_INTERNAL_AUTH, data = challenge), "INTERNAL_AUTH")
        val part0 = requireOk(sendVault(INS_GET_SIGNATURE, p1 = 0, expectData = true), "GET_SIGNATURE(0)").data
        val part1 = requireOk(sendVault(INS_GET_SIGNATURE, p1 = 1, expectData = true), "GET_SIGNATURE(1)").data
        return part0 + part1
    }

    suspend fun getProfile(): CardProfile {
        val r = sendVault(INS_GET_PROFILE, expectData = true)
        if (r.sw == 0x6A88) return CardProfile()
        requireOk(r, "GET_PROFILE")
        return parseProfileTlv(r.data)
    }

    suspend fun setProfile(profile: CardProfile) {
        val tlv = encodeProfileTlv(profile)
        require(tlv.isNotEmpty()) { "Vui lòng nhập ít nhất một thông tin hồ sơ" }
        requireOk(sendVault(INS_SET_PROFILE, data = tlv), "SET_PROFILE")
    }

    suspend fun readAvatar(): ByteArray {
        val total = requireOk(sendVault(INS_GET_AVATAR, p1 = 0xFF, expectData = true), "GET_AVATAR(count)").data[0].toInt() and 0xFF
        if (total == 0) return ByteArray(0)
        val out = ByteArrayOutputStream()
        for (i in 0 until total) {
            out.write(requireOk(sendVault(INS_GET_AVATAR, p1 = i, expectData = true), "GET_AVATAR($i)").data)
        }
        return out.toByteArray()
    }

    suspend fun writeAvatar(jpegBytes: ByteArray) {
        require(jpegBytes.isNotEmpty() && jpegBytes.size <= 16 * AVATAR_CHUNK) {
            "Ảnh tối đa 3.072 byte (hiện ${jpegBytes.size} byte)"
        }
        val total = (jpegBytes.size + AVATAR_CHUNK - 1) / AVATAR_CHUNK
        for (i in 0 until total) {
            val from = i * AVATAR_CHUNK
            val to = minOf(jpegBytes.size, from + AVATAR_CHUNK)
            requireOk(
                sendVault(INS_SET_AVATAR, p1 = i, p2 = total, data = jpegBytes.copyOfRange(from, to)),
                "SET_AVATAR($i/$total)"
            )
        }
    }

    suspend fun listSlots(): List<Int> {
        val bitmap = requireOk(sendVault(INS_LIST_SLOTS, expectData = true), "LIST_SLOTS").data
        return slotsOf(bitmap)
    }

    suspend fun getMeta(slot: Int): VaultEntryMeta {
        val data = requireOk(sendVault(INS_GET_META, p1 = slot, expectData = true), "GET_META($slot)").data
        return parseMetaTlv(slot, data)
    }

    suspend fun getPassword(slot: Int): String? {
        val r = sendVault(INS_GET_PASSWORD, p1 = slot, expectData = true)
        if (r.sw == 0x6A88) return null
        requireOk(r, "GET_PASSWORD($slot)")
        return String(r.data, StandardCharsets.UTF_8)
    }

    suspend fun addEntry(meta: VaultEntryMeta, password: String): Int {
        val tlv = encodeMetaTlv(meta)
        val slotBytes = requireOk(sendVault(INS_ADD_ENTRY, data = tlv, expectData = true), "ADD_ENTRY").data
        val slot = slotBytes[0].toInt() and 0xFF
        if (password.isNotEmpty()) {
            setPassword(slot, password)
        }
        return slot
    }

    suspend fun updateMeta(slot: Int, meta: VaultEntryMeta) {
        val tlv = encodeMetaTlv(meta)
        requireOk(sendVault(INS_UPDATE_META, p1 = slot, data = tlv), "UPDATE_META($slot)")
    }

    suspend fun setPassword(slot: Int, password: String) {
        val bytes = password.toByteArray(StandardCharsets.UTF_8)
        require(bytes.isNotEmpty() && bytes.size <= 64) { "Mật khẩu phải dài 1–64 byte" }
        requireOk(sendVault(INS_SET_PASSWORD, p1 = slot, data = bytes), "SET_PASSWORD($slot)")
    }

    suspend fun deleteEntry(slot: Int) {
        requireOk(sendVault(INS_DELETE_ENTRY, p1 = slot), "DELETE_ENTRY($slot)")
    }

    suspend fun search(groupFilter: EntryGroup?, keyword: String): List<Int> {
        val p1 = groupFilter?.searchP1 ?: 0
        val kwBytes = keyword.trim().toByteArray(StandardCharsets.UTF_8)
        require(kwBytes.size <= 32) { "Từ khoá tối đa 32 byte" }
        val bitmap = requireOk(
            sendVault(INS_SEARCH, p1 = p1, data = kwBytes.takeIf { it.isNotEmpty() }, expectData = true),
            "SEARCH"
        ).data
        return slotsOf(bitmap)
    }

    suspend fun genPassword(length: Int, flags: Int): String {
        val data = requireOk(
            sendVault(INS_GEN_PASSWORD, p1 = length, p2 = flags, expectData = true),
            "GEN_PASSWORD"
        ).data
        return String(data, StandardCharsets.US_ASCII)
    }

    suspend fun backup(passphrase: String): BackupFile {
        val passBytes = passphrase.toByteArray(StandardCharsets.UTF_8)
        require(passBytes.size in 8..64) { "Passphrase phải dài 8–64 ký tự" }
        val header = requireOk(sendVault(INS_BACKUP_BEGIN, data = passBytes, expectData = true), "BACKUP_BEGIN").data
        val file = BackupFile(header)
        for (slot in listSlots()) {
            val meta = requireOk(sendVault(INS_BACKUP_READ, p1 = slot, p2 = 0, expectData = true), "BACKUP_READ(meta)").data
            val pwResp = sendVault(INS_BACKUP_READ, p1 = slot, p2 = 1, expectData = true)
            val pw = if (pwResp.sw == 0x6A88) null else requireOk(pwResp, "BACKUP_READ(pw)").data
            file.add(slot, meta, pw)
        }
        return file
    }

    suspend fun restore(passphrase: String, file: BackupFile) {
        val passBytes = passphrase.toByteArray(StandardCharsets.UTF_8)
        require(passBytes.size in 8..64) { "Passphrase phải dài 8–64 ký tự" }
        val payload = byteArrayOf(passBytes.size.toByte()) + passBytes + file.header
        requireOk(sendVault(INS_RESTORE_BEGIN, data = payload), "RESTORE_BEGIN")
        for (entry in file.entries) {
            requireOk(sendVault(INS_RESTORE_WRITE, p1 = entry.slot, p2 = 0, data = entry.meta), "RESTORE_WRITE(meta)")
            val pw = entry.password
            if (pw != null) {
                requireOk(sendVault(INS_RESTORE_WRITE, p1 = entry.slot, p2 = 1, data = pw), "RESTORE_WRITE(pw)")
            }
        }
    }

    suspend fun adminChallenge(): ByteArray =
        requireOk(sendVault(INS_ADMIN_CHALLENGE, expectData = true), "ADMIN_CHALLENGE").data

    /**
     * ADMIN_AUTH với phạm vi quyền ở P1 (1 = chỉ khoá, 2 = chỉ mở khoá, 3 = chỉ thu hồi).
     * Phản hồi server tính bằng khoá phạm vi, nên phiên admin này chỉ làm được đúng thao tác đang chờ.
     */
    suspend fun adminAuth(response: ByteArray, scope: Int) {
        requireOk(sendVault(INS_ADMIN_AUTH, p1 = scope, data = response), "ADMIN_AUTH")
    }

    suspend fun adminLock(lock: Boolean) {
        requireOk(sendVault(INS_ADMIN_LOCK, p1 = if (lock) 1 else 0), "ADMIN_LOCK")
    }

    suspend fun revoke() {
        requireOk(sendVault(INS_REVOKE), "REVOKE")
    }

    companion object {
        val AID = byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55, 0x00, 0x01)
        const val CLA = 0x80
        const val AVATAR_CHUNK = 192

        const val INS_GET_STATUS = 0x11
        const val INS_VERIFY_PIN = 0x20
        const val INS_CHANGE_PIN = 0x21
        const val INS_UNBLOCK_PUK = 0x22
        const val INS_LOGOUT = 0x23
        const val INS_INTERNAL_AUTH = 0x30
        const val INS_GET_SIGNATURE = 0x31
        const val INS_SET_PROFILE = 0x40
        const val INS_GET_PROFILE = 0x41
        const val INS_SET_AVATAR = 0x42
        const val INS_GET_AVATAR = 0x43
        const val INS_LIST_SLOTS = 0x50
        const val INS_ADD_ENTRY = 0x51
        const val INS_UPDATE_META = 0x52
        const val INS_SET_PASSWORD = 0x53
        const val INS_GET_META = 0x54
        const val INS_GET_PASSWORD = 0x55
        const val INS_DELETE_ENTRY = 0x56
        const val INS_SEARCH = 0x57
        const val INS_GEN_PASSWORD = 0x58
        const val INS_BACKUP_BEGIN = 0x60
        const val INS_BACKUP_READ = 0x61
        const val INS_RESTORE_BEGIN = 0x62
        const val INS_RESTORE_WRITE = 0x63
        const val INS_ADMIN_CHALLENGE = 0x70
        const val INS_ADMIN_AUTH = 0x71
        const val INS_ADMIN_LOCK = 0x72
        const val INS_REVOKE = 0x73

        const val GEN_LOWER = 0x01
        const val GEN_UPPER = 0x02
        const val GEN_DIGIT = 0x04
        const val GEN_SYMBOL = 0x08

        fun requireOk(resp: ApduResp, context: String): ApduResp {
            if (!resp.isOk) throw VaultCardException.fromSw(resp.sw, context)
            return resp
        }

        private fun lvAscii(value: String): ByteArray {
            val b = value.toByteArray(StandardCharsets.US_ASCII)
            return byteArrayOf(b.size.toByte()) + b
        }

        private fun slotsOf(bitmap: ByteArray): List<Int> {
            val result = mutableListOf<Int>()
            for (i in 0 until 32) {
                if ((bitmap[i shr 3].toInt() and (1 shl (i and 7))) != 0) {
                    result.add(i)
                }
            }
            return result
        }

        private fun tlv(tag: Int, bytes: ByteArray): ByteArray =
            byteArrayOf(tag.toByte(), bytes.size.toByte()) + bytes

        private fun parseTlvMap(data: ByteArray): Map<Int, ByteArray> {
            val map = mutableMapOf<Int, ByteArray>()
            var off = 0
            while (off + 2 <= data.size) {
                val tag = data[off].toInt() and 0xFF
                val len = data[off + 1].toInt() and 0xFF
                if (off + 2 + len > data.size) break
                map[tag] = data.copyOfRange(off + 2, off + 2 + len)
                off += 2 + len
            }
            return map
        }

        fun parseProfileTlv(data: ByteArray): CardProfile {
            val map = parseTlvMap(data)
            fun str(tag: Int) = map[tag]?.let { String(it, StandardCharsets.UTF_8) }.orEmpty()
            return CardProfile(
                name = str(0x01),
                dob = str(0x02),
                email = str(0x03),
                phone = str(0x04)
            )
        }

        fun encodeProfileTlv(p: CardProfile): ByteArray {
            val out = ByteArrayOutputStream()
            fun put(tag: Int, value: String, maxBytes: Int, exactBytes: Int? = null, label: String) {
                val trimmed = value.trim()
                if (trimmed.isEmpty()) return
                val bytes = trimmed.toByteArray(StandardCharsets.UTF_8)
                if (exactBytes != null) {
                    require(bytes.size == exactBytes) { "$label phải đúng $exactBytes ký tự (vd 2004-05-17)" }
                } else {
                    require(bytes.size <= maxBytes) { "$label tối đa $maxBytes byte" }
                }
                out.write(tlv(tag, bytes))
            }
            put(0x01, p.name, 64, label = "Họ tên")
            put(0x02, p.dob, 10, exactBytes = 10, label = "Ngày sinh")
            put(0x03, p.email, 64, label = "Email")
            put(0x04, p.phone, 16, label = "Số điện thoại")
            return out.toByteArray()
        }

        fun parseMetaTlv(slot: Int, data: ByteArray): VaultEntryMeta {
            val map = parseTlvMap(data)
            fun str(tag: Int) = map[tag]?.let { String(it, StandardCharsets.UTF_8) }.orEmpty()
            val groupCode = map[0x14]?.firstOrNull()?.toInt()?.and(0xFF) ?: 0
            return VaultEntryMeta(
                slot = slot,
                service = str(0x10),
                url = str(0x11),
                username = str(0x12),
                note = str(0x13),
                group = EntryGroup.fromCode(groupCode)
            )
        }

        fun encodeMetaTlv(m: VaultEntryMeta): ByteArray {
            val out = ByteArrayOutputStream()
            val serviceBytes = m.service.trim().toByteArray(StandardCharsets.UTF_8)
            require(serviceBytes.isNotEmpty() && serviceBytes.size <= 32) { "Tên dịch vụ bắt buộc, tối đa 32 byte" }
            out.write(tlv(0x10, serviceBytes))

            fun opt(tag: Int, value: String, maxBytes: Int, label: String) {
                val trimmed = value.trim()
                if (trimmed.isEmpty()) return
                val bytes = trimmed.toByteArray(StandardCharsets.UTF_8)
                require(bytes.size <= maxBytes) { "$label tối đa $maxBytes byte" }
                out.write(tlv(tag, bytes))
            }
            opt(0x11, m.url, 64, "URL")
            opt(0x12, m.username, 48, "Tên đăng nhập")
            opt(0x13, m.note, 48, "Ghi chú")
            out.write(tlv(0x14, byteArrayOf(m.group.code.toByte())))
            return out.toByteArray()
        }
    }
}
