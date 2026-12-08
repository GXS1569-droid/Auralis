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
    private const val MAX_ARTWORK_SIZE = 16 * 1024 * 1024
    private const val MAX_TEXT_CHARS = 16 * 1024
    private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    fun writeTaggedCopy(
        source: InputStream,
        destination: OutputStream,
        title: String,
        artist: String,
        album: String,
        artworkBytes: ByteArray? = null,
        artworkMimeType: String? = null
    ) {
        // Validate all metadata/artwork before consuming the source or writing any destination bytes.
        val frames = buildFrames(title, artist, album, artworkBytes, artworkMimeType)
        require(frames.size <= 0x0FFFFFFF) { "The generated ID3 tag is too large." }
        val input = if (source is BufferedInputStream) source else BufferedInputStream(source)
        val header = ByteArray(10)
        var headerBytes = 0
        while (headerBytes < header.size) {
            val read = input.read(header, headerBytes, header.size - headerBytes)
            if (read < 0) break
            if (read == 0) {
                // Some custom streams can report zero progress for a non-empty read.
                // Fall back to a single-byte read so header inspection cannot spin forever.
                val single = input.read()
                if (single < 0) break
                header[headerBytes++] = single.toByte()
            } else {
                headerBytes += read
            }
        }

        val hasId3Prefix = headerBytes >= 3 &&
            header[0] == 'I'.code.toByte() &&
            header[1] == 'D'.code.toByte() &&
            header[2] == '3'.code.toByte()
        require(!hasId3Prefix || headerBytes == 10) {
            "The existing ID3 header is truncated."
        }
        val hasId3Header = hasId3Prefix && headerBytes == 10

        if (!hasId3Header) {
            if (headerBytes > 0) destination.write(header, 0, headerBytes)
        } else {
            val majorVersion = header[3].toInt() and 0xFF
            val revision = header[4].toInt() and 0xFF
            val flags = header[5].toInt() and 0xFF
            require(majorVersion in 2..4 && revision == 0) {
                "Unsupported ID3 version: 2.$majorVersion.$revision"
            }
            val allowedFlags = when (majorVersion) {
                2 -> 0xC0 // Unsynchronisation and compression.
                3 -> 0xE0 // Unsynchronisation, extended header and experimental indicator.
                else -> 0xF0 // Includes the v2.4 footer flag, rejected below.
            }
            require((flags and allowedFlags.inv()) == 0) {
                "Existing ID3 tag contains reserved header flags."
            }
            require(!(majorVersion == 4 && (flags and 0x10) != 0)) {
                "ID3v2.4 footer tags are not supported for safe replacement."
            }
            val oldTagSize = decodeSynchsafe(header, 6)
            require(oldTagSize in 0..MAX_EXISTING_TAG_SIZE) { "Existing ID3 tag size is invalid." }
            skipFully(input, oldTagSize.toLong())
        }

        destination.write(byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0))
        destination.write(encodeSynchsafe(frames.size))
        destination.write(frames)
        copyToSafely(input, destination)
        destination.flush()
    }

    /**
     * InputStream implementations should not return zero for a non-empty read,
     * but custom/provider streams sometimes do. Fall back to a single-byte read
     * so export cannot spin forever and every source byte is either copied or EOF.
     */
    private fun copyToSafely(input: InputStream, destination: OutputStream) {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val read = input.read(buffer, 0, buffer.size)
            when {
                read < 0 -> return
                read == 0 -> {
                    val single = input.read()
                    if (single < 0) return
                    destination.write(single)
                }
                else -> destination.write(buffer, 0, read)
            }
        }
    }

    private fun buildFrames(
        title: String,
        artist: String,
        album: String,
        artworkBytes: ByteArray?,
        artworkMimeType: String?
    ): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        writeTextFrame(output, "TIT2", title)
        writeTextFrame(output, "TPE1", artist)
        writeTextFrame(output, "TALB", album)
        if (artworkBytes != null) writeArtworkFrame(output, artworkBytes, artworkMimeType)
        return output.toByteArray()
    }

    private fun writeTextFrame(output: OutputStream, id: String, value: String) {
        require(value.length <= MAX_TEXT_CHARS) { "Metadata text must be 16,384 characters or fewer." }
        val text = value.toByteArray(StandardCharsets.UTF_16LE)
        val body = ByteArray(text.size + 3)
        body[0] = 1
        body[1] = 0xFF.toByte()
        body[2] = 0xFE.toByte()
        text.copyInto(body, 3)
        writeRawFrame(output, id, body)
    }

    private fun writeArtworkFrame(output: OutputStream, image: ByteArray, requestedMimeType: String?) {
        require(image.isNotEmpty() && image.size <= MAX_ARTWORK_SIZE) {
            "Artwork must be between 1 byte and 16 MB."
        }
        val mime = when (requestedMimeType?.lowercase()) {
            "image/jpeg", "image/jpg" -> "image/jpeg"
            "image/png" -> "image/png"
            null, "" -> when {
                image.size >= 3 && image[0] == 0xFF.toByte() && image[1] == 0xD8.toByte() && image[2] == 0xFF.toByte() -> "image/jpeg"
                image.size >= 8 && image.copyOfRange(0, 8).contentEquals(PNG_SIGNATURE) -> "image/png"
                else -> throw IllegalArgumentException("Artwork must be a JPEG or PNG image.")
            }
            else -> throw IllegalArgumentException("Only JPEG and PNG artwork can be embedded.")
        }
        if (mime == "image/jpeg") {
            require(image.size >= 3 && image[0] == 0xFF.toByte() && image[1] == 0xD8.toByte() && image[2] == 0xFF.toByte()) {
                "Artwork content does not match its JPEG type."
            }
        } else {
            require(image.size >= 8 && image.copyOfRange(0, 8).contentEquals(PNG_SIGNATURE)) {
                "Artwork content does not match its PNG type."
            }
        }
        val mimeBytes = mime.toByteArray(StandardCharsets.ISO_8859_1)
        val body = ByteArray(1 + mimeBytes.size + 1 + 1 + 1 + image.size)
        body[0] = 0 // ISO-8859-1 encoding for MIME and empty description.
        mimeBytes.copyInto(body, 1)
        body[1 + mimeBytes.size] = 0
        body[2 + mimeBytes.size] = 3 // Front cover.
        body[3 + mimeBytes.size] = 0 // Empty description terminator.
        image.copyInto(body, 4 + mimeBytes.size)
        writeRawFrame(output, "APIC", body)
    }

    private fun writeRawFrame(output: OutputStream, id: String, body: ByteArray) {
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
