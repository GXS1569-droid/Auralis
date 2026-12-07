package com.auralis.music

import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets

/**
 * Writes a standards-based ID3v2.3 tag to a new MP3 copy.
 * The original source stream is never modified.
 */
internal object Mp3Id3TagWriter {
    private const val MAX_EXISTING_TAG_SIZE = 256 * 1024 * 1024
    fun writeTaggedCopy(
        source: InputStream,
        destination: OutputStream,
        title: String,
        artist: String,
        album: String
    ) {
        val input = if (source is BufferedInputStream) source else BufferedInputStream(source)
        val header = ByteArray(10)
        var headerBytes = 0
        while (headerBytes < header.size) {
            val read = input.read(header, headerBytes, header.size - headerBytes)
            if (read < 0) break
            headerBytes += read
        }

        val hasId3Header = headerBytes == 10 &&
            header[0] == 'I'.code.toByte() &&
            header[1] == 'D'.code.toByte() &&
            header[2] == '3'.code.toByte()

        if (!hasId3Header) {
            if (headerBytes > 0) destination.write(header, 0, headerBytes)
        } else {
            val majorVersion = header[3].toInt() and 0xFF
            require(majorVersion in 2..4) { "Unsupported ID3 version: 2.$majorVersion" }
            val oldTagSize = decodeSynchsafe(header, 6)
            require(oldTagSize in 0..MAX_EXISTING_TAG_SIZE) { "Existing ID3 tag size is invalid." }
            skipFully(input, oldTagSize.toLong())
        }

        val frames = buildFrames(title, artist, album)
        destination.write(byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0))
        destination.write(encodeSynchsafe(frames.size))
        destination.write(frames)
        input.copyTo(destination)
        destination.flush()
    }

    private fun buildFrames(title: String, artist: String, album: String): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        writeFrame(output, "TIT2", title)
        writeFrame(output, "TPE1", artist)
        writeFrame(output, "TALB", album)
        return output.toByteArray()
    }

    private fun writeFrame(output: OutputStream, id: String, value: String) {
        val text = value.toByteArray(StandardCharsets.UTF_16LE)
        val body = ByteArray(text.size + 3)
        body[0] = 1
        body[1] = 0xFF.toByte()
        body[2] = 0xFE.toByte()
        text.copyInto(body, 3)
        output.write(id.toByteArray(StandardCharsets.US_ASCII))
        output.write(byteArrayOf(
            (body.size ushr 24).toByte(),
            (body.size ushr 16).toByte(),
            (body.size ushr 8).toByte(),
            body.size.toByte(),
            0,
            0
        ))
        output.write(body)
    }

    private fun decodeSynchsafe(bytes: ByteArray, offset: Int): Int {
        val sizeBytes = bytes.copyOfRange(offset, offset + 4)
        require(sizeBytes.all { (it.toInt() and 0x80) == 0 }) {
            "Existing ID3 tag has an invalid synchsafe size."
        }
        return ((sizeBytes[0].toInt() and 0x7F) shl 21) or
            ((sizeBytes[1].toInt() and 0x7F) shl 14) or
            ((sizeBytes[2].toInt() and 0x7F) shl 7) or
            (sizeBytes[3].toInt() and 0x7F)
    }

    private fun encodeSynchsafe(value: Int): ByteArray = byteArrayOf(
        ((value ushr 21) and 0x7F).toByte(),
        ((value ushr 14) and 0x7F).toByte(),
        ((value ushr 7) and 0x7F).toByte(),
        (value and 0x7F).toByte()
    )

    private fun skipFully(input: InputStream, bytesToSkip: Long) {
        var remaining = bytesToSkip
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                if (input.read() < 0) {
                    throw IllegalArgumentException("The existing ID3 tag is truncated.")
                }
                remaining--
            }
        }
    }
}
