package com.example.cardrecognition.card

import java.io.ByteArrayOutputStream

enum class CardState(val code: Int, val label: String, val serverName: String) {
    UNISSUED(0x00, "Chưa phát hành", "UNKNOWN"),
    ACTIVE(0x01, "Hoạt động", "ACTIVE"),
    PIN_BLOCKED(0x02, "Khoá PIN", "PIN_BLOCKED"),
    ADMIN_LOCKED(0x03, "Bị admin khoá", "ADMIN_LOCKED"),
    REVOKED(0x04, "Đã thu hồi", "REVOKED"),
    DISABLED(0x05, "Vô hiệu vĩnh viễn", "DISABLED"), // chỉ còn ở thẻ cài applet cũ
    PUK_BLOCKED(0x06, "Khoá PUK", "PUK_BLOCKED"),     // sai PUK 5 lần, chờ admin khôi phục tại quầy
    UNKNOWN(-1, "Không xác định", "UNKNOWN");

    companion object {
        fun fromCode(code: Int): CardState = entries.firstOrNull { it.code == code } ?: UNKNOWN
    }
}

enum class ConnectionMode(val label: String) {
    SIMULATOR("Simulator (PC Bridge)"),
    NFC("Thẻ NFC thật")
}

enum class EntryGroup(val code: Int, val searchP1: Int, val label: String) {
    EMAIL(1, 1, "Email"),
    SOCIAL(2, 2, "Mạng xã hội"),
    BANK(3, 3, "Ngân hàng"),
    WORK(4, 4, "Công việc"),
    SHOPPING(5, 5, "Mua sắm"),
    OTHER(0, 0x80, "Khác");

    companion object {
        fun fromCode(code: Int): EntryGroup = entries.firstOrNull { it.code == code } ?: OTHER
    }
}

data class ApduResp(val data: ByteArray, val sw: Int) {
    val isOk: Boolean get() = sw == 0x9000

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ApduResp) return false
        return sw == other.sw && data.contentEquals(other.data)
    }

    override fun hashCode(): Int = 31 * data.contentHashCode() + sw
}

data class CardStatus(
    val state: CardState,
    val cardId: String,
    val pinTriesLeft: Int,
    val pukTriesLeft: Int
)

data class CardProfile(
    val name: String = "",
    val dob: String = "",
    val email: String = "",
    val phone: String = ""
)

data class VaultEntryMeta(
    val slot: Int,
    val service: String,
    val url: String = "",
    val username: String = "",
    val note: String = "",
    val group: EntryGroup = EntryGroup.OTHER
)

data class BackupRecord(
    val id: Long,
    val cardId: String,
    val entries: Int,
    val size: Int,
    val createdAt: String
)

class BackupFile(header: ByteArray) {
    data class Entry(val slot: Int, val meta: ByteArray, val password: ByteArray?) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Entry) return false
            return slot == other.slot && meta.contentEquals(other.meta) &&
                ((password == null && other.password == null) ||
                    (password != null && other.password != null && password.contentEquals(other.password)))
        }

        override fun hashCode(): Int {
            var result = slot
            result = 31 * result + meta.contentHashCode()
            result = 31 * result + (password?.contentHashCode() ?: 0)
            return result
        }
    }

    val header: ByteArray = header.copyOf()
    private val _entries = mutableListOf<Entry>()
    val entries: List<Entry> get() = _entries

    init {
        require(header.size == HEADER_LEN) { "Header sao lưu phải dài 48 byte" }
    }

    fun add(slot: Int, meta: ByteArray, password: ByteArray?) {
        _entries.add(Entry(slot, meta, password))
    }

    fun toBytes(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(MAGIC)
        out.write(header)
        out.write(_entries.size)
        for (e in _entries) {
            out.write(e.slot)
            out.write(e.meta.size)
            out.write(e.meta)
            val pw = e.password
            if (pw == null) {
                out.write(0)
            } else {
                out.write(pw.size)
                out.write(pw)
            }
        }
        return out.toByteArray()
    }

    companion object {
        const val HEADER_LEN = 48
        private val MAGIC = byteArrayOf('V'.code.toByte(), 'B'.code.toByte(), 'K'.code.toByte(), '1'.code.toByte())

        fun parse(bytes: ByteArray): BackupFile {
            if (bytes.size < 4 + HEADER_LEN + 1 || !bytes.copyOfRange(0, 4).contentEquals(MAGIC)) {
                throw IllegalArgumentException("Không phải file sao lưu VBK1 hợp lệ")
            }
            var p = 4
            val file = BackupFile(bytes.copyOfRange(p, p + HEADER_LEN))
            p += HEADER_LEN
            val count = bytes[p++].toInt() and 0xFF
            repeat(count) {
                val slot = bytes[p++].toInt() and 0xFF
                val ml = bytes[p++].toInt() and 0xFF
                val meta = bytes.copyOfRange(p, p + ml)
                p += ml
                val pl = bytes[p++].toInt() and 0xFF
                val pw = if (pl == 0) null else bytes.copyOfRange(p, p + pl)
                p += pl
                file.add(slot, meta, pw)
            }
            if (p != bytes.size) {
                throw IllegalArgumentException("File sao lưu bị thừa dữ liệu")
            }
            return file
        }
    }
}

class VaultCardException(
    val sw: Int,
    override val message: String
) : Exception(message) {
    val isWrongCode: Boolean get() = (sw and 0xFFF0) == 0x63C0
    val triesLeft: Int get() = if (isWrongCode) sw and 0x0F else -1
    val isBlocked: Boolean get() = sw == 0x6983
    val isNotAuth: Boolean get() = sw == 0x6982
    val isNotFound: Boolean get() = sw == 0x6A88

    companion object {
        fun fromSw(sw: Int, context: String = "Lệnh thẻ"): VaultCardException {
            val msg = when {
                sw == 0x6982 -> "Chưa xác thực PIN hoặc quyền quản trị"
                sw == 0x6983 -> "Thẻ đã bị khoá PIN hoặc hết lượt thử PUK"
                sw == 0x6985 -> "Trạng thái thẻ không cho phép thao tác này"
                sw == 0x6A80 -> "Dữ liệu không đúng định dạng yêu cầu"
                sw == 0x6A84 -> "Két mật khẩu đã đầy (tối đa 32 ô)"
                sw == 0x6A88 -> "Chưa có dữ liệu"
                sw == 0x6300 -> "Passphrase sao lưu không đúng"
                (sw and 0xFFF0) == 0x63C0 -> "Sai mã xác thực, còn ${sw and 0x0F} lần thử"
                sw == 0x6700 -> "Sai độ dài dữ liệu"
                else -> "$context thất bại (SW=${"%04X".format(sw)})"
            }
            return VaultCardException(sw, msg)
        }
    }
}

object HexUtil {
    fun encode(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    fun decode(hex: String): ByteArray {
        val clean = hex.trim()
        require(clean.length % 2 == 0) { "Chuỗi hex không hợp lệ" }
        return ByteArray(clean.length / 2) { i ->
            clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }
}
