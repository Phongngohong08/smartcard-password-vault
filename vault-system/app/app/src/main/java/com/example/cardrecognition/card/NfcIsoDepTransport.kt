package com.example.cardrecognition.card

import android.nfc.Tag
import android.nfc.tech.IsoDep
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Giao tiếp trực tiếp với thẻ thông minh thật qua NFC IsoDep (ISO 14443-4).
 */
class NfcIsoDepTransport(
    private val ioDispatcher: CoroutineDispatcher
) : CardTransport {

    @Volatile
    private var isoDep: IsoDep? = null

    fun attachTag(tag: Tag) {
        val dep = IsoDep.get(tag)
            ?: throw IllegalStateException("Thẻ NFC không hỗ trợ chuẩn IsoDep (ISO 14443-4)")
        isoDep = dep
    }

    override suspend fun open() = withContext(ioDispatcher) {
        val dep = isoDep ?: throw IllegalStateException("Chưa chạm thẻ NFC")
        if (!dep.isConnected) {
            dep.connect()
        }
        dep.timeout = 5000
    }

    override suspend fun transmit(command: ByteArray): ByteArray = withContext(ioDispatcher) {
        val dep = isoDep ?: throw IllegalStateException("Mất kết nối thẻ NFC")
        if (!dep.isConnected) {
            dep.connect()
            dep.timeout = 5000
        }
        dep.transceive(command)
    }

    override suspend fun close() = withContext(ioDispatcher) {
        runCatching { isoDep?.close() }
        isoDep = null
    }
}
