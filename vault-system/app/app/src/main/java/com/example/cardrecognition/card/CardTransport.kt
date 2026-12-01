package com.example.cardrecognition.card

interface CardTransport {
    suspend fun open()
    suspend fun transmit(command: ByteArray): ByteArray
    suspend fun close()
}
