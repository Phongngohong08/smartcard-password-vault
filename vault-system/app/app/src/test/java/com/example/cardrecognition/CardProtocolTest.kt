package com.example.cardrecognition

import com.example.cardrecognition.card.BackupFile
import com.example.cardrecognition.card.CardProfile
import com.example.cardrecognition.card.EntryGroup
import com.example.cardrecognition.card.HexUtil
import com.example.cardrecognition.card.VaultCardClient
import com.example.cardrecognition.card.VaultEntryMeta
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CardProtocolTest {

    @Test
    fun profileTlvRoundtrip() {
        val original = CardProfile(
            name = "Nguyễn Văn An",
            dob = "2004-05-17",
            email = "an@example.com",
            phone = "0901234567"
        )
        val encoded = VaultCardClient.encodeProfileTlv(original)
        val decoded = VaultCardClient.parseProfileTlv(encoded)
        assertEquals(original, decoded)
    }

    @Test
    fun entryMetaTlvRoundtrip() {
        val original = VaultEntryMeta(
            slot = 3,
            service = "Jira công ty",
            url = "https://jira.example.com",
            username = "an.nv",
            note = "VPN trước",
            group = EntryGroup.WORK
        )
        val encoded = VaultCardClient.encodeMetaTlv(original)
        val decoded = VaultCardClient.parseMetaTlv(3, encoded)
        assertEquals(original, decoded)
    }

    @Test
    fun backupFileVbk1Roundtrip() {
        val header = ByteArray(BackupFile.HEADER_LEN) { it.toByte() }
        val file = BackupFile(header)
        file.add(0, byteArrayOf(1, 2, 3), byteArrayOf(4, 5, 6, 7))
        file.add(5, byteArrayOf(9, 8), null)

        val parsed = BackupFile.parse(file.toBytes())
        assertArrayEquals(header, parsed.header)
        assertEquals(2, parsed.entries.size)
        assertEquals(0, parsed.entries[0].slot)
        assertArrayEquals(byteArrayOf(4, 5, 6, 7), parsed.entries[0].password)
        assertEquals(5, parsed.entries[1].slot)
        assertNull(parsed.entries[1].password)
    }

    @Test
    fun hexEncodeDecode() {
        val raw = byteArrayOf(0x00, 0x7F, 0x80.toByte(), 0xFF.toByte())
        val hex = HexUtil.encode(raw)
        assertEquals("007f80ff", hex)
        assertArrayEquals(raw, HexUtil.decode(hex))
    }
}
