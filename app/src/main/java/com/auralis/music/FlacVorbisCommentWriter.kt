package com.auralis.music

import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets

/**
 * Rewrites native FLAC Vorbis comments into a new copy.
 * Audio frames and unrelated metadata blocks are preserved byte-for-byte.
 */
internal object FlacVorbisCommentWriter {
    private const val MAX_METADATA_BYTES = 64 * 1024 * 1024
    private const val MAX_COMMENT_BYTES = 16 * 1024
    private const val VENDOR = "AURALIS"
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
        val comments = listOf("TITLE" to title, "ARTIST" to artist, "ALBUM" to album)
        comments.forEach { (_, value) ->
            require(value.length <= MAX_COMMENT_BYTES) {
                "Metadata text must be 16,384 characters or fewer."
            }
        }
        val pictureBlock = artworkBytes?.let { buildPictureBlock(it, artworkMimeType) }
        val input = if (source is BufferedInputStream) source else BufferedInputStream(source)
        val marker = ByteArray(4)
        readFully(input, marker, "The FLAC marker is truncated.")
        require(marker.contentEquals(byteArrayOf(0x66, 0x4C, 0x61, 0x43))) {
            "The source is not a native FLAC file."
        }

        val blocks = mutableListOf<Pair<Int, ByteArray>>()
        var totalMetadataBytes = 0
        var metadataBlockCount = 0
        var foundStreamInfo = false
        var foundComments = false
        var isLast: Boolean
        do {
            val header = ByteArray(4)
            readFully(input, header, "A FLAC metadata header is truncated.")
            val flags = header[0].toInt() and 0xFF
            isLast = (flags and 0x80) != 0
            val type = flags and 0x7F
            val length = ((header[1].toInt() and 0xFF) shl 16) or
                ((header[2].toInt() and 0xFF) shl 8) or
                (header[3].toInt() and 0xFF)
            require(type != 127) { "The FLAC metadata block type is invalid." }
            require(++metadataBlockCount <= 1_024) { "The FLAC file contains too many metadata blocks." }
            require(blocks.isNotEmpty() || type == 0) { "The FLAC STREAMINFO block must be first." }
            require(length <= MAX_METADATA_BYTES - totalMetadataBytes) {
                "FLAC metadata exceeds the 64 MB safety limit."
            }
            require(type != 0 || (!foundStreamInfo && length == 34)) {
                "The FLAC STREAMINFO block is duplicated or malformed."
            }
            if (type == 0) foundStreamInfo = true
            val data = ByteArray(length)
            readFully(input, data, "A FLAC metadata block is truncated.")
            totalMetadataBytes += length
            if (type == 4) {
                require(!foundComments) { "Multiple FLAC Vorbis comment blocks are not supported." }
                foundComments = true
            } else if (type == 6 && pictureBlock != null && isFrontCoverPicture(data)) {
                // Replace old front covers so readers do not keep selecting stale artwork.
            } else {
                blocks += type to data
            }
        } while (!isLast)

        require(foundStreamInfo) { "The FLAC STREAMINFO block is missing." }
        val commentBlock = buildCommentBlock(comments)
        if (pictureBlock != null) blocks += 6 to pictureBlock
        blocks += 4 to commentBlock
        require(blocks.all { it.second.size <= 0xFFFFFF }) {
            "A generated FLAC metadata block exceeds the 24-bit block-size limit."
        }
        require(blocks.sumOf { it.second.size.toLong() } <= MAX_METADATA_BYTES) {
            "Generated FLAC metadata exceeds the 64 MB safety limit."
        }

        destination.write(marker)
        blocks.forEachIndexed { index, (type, data) ->
            val lastFlag = if (index == blocks.lastIndex) 0x80 else 0
            destination.write(lastFlag or type)
            destination.write((data.size ushr 16) and 0xFF)
            destination.write((data.size ushr 8) and 0xFF)
            destination.write(data.size and 0xFF)
            destination.write(data)
        }
        copyToSafely(input, destination)
        destination.flush()
    }


    /**
     * Builds a FLAC PICTURE metadata block for a selected front cover.
     * Dimensions are zero (unknown); FLAC permits unknown image properties.
     */
    private fun buildPictureBlock(image: ByteArray, requestedMimeType: String?): ByteArray {
        require(image.isNotEmpty() && image.size <= 16 * 1024 * 1024) {
            "Artwork must be between 1 byte and 16 MB."
        }
        val mime = when (requestedMimeType?.lowercase()) {
            "image/jpeg", "image/jpg" -> "image/jpeg"
            "image/png" -> "image/png"
            null, "" -> when {
                image.size >= 3 && image[0] == 0xFF.toByte() &&
                    image[1] == 0xD8.toByte() && image[2] == 0xFF.toByte() -> "image/jpeg"
                image.size >= 8 && image.copyOfRange(0, 8).contentEquals(PNG_SIGNATURE) -> "image/png"
                else -> throw IllegalArgumentException("Artwork must be a JPEG or PNG image.")
            }
            else -> throw IllegalArgumentException("Only JPEG and PNG artwork can be embedded.")
        }
        if (mime == "image/jpeg") {
            require(image.size >= 3 && image[0] == 0xFF.toByte() &&
                image[1] == 0xD8.toByte() && image[2] == 0xFF.toByte()) {
                "Artwork content does not match its JPEG type."
            }
        } else {
            require(image.size >= 8 && image.copyOfRange(0, 8).contentEquals(PNG_SIGNATURE)) {
                "Artwork content does not match its PNG type."
            }
        }
        val mimeBytes = mime.toByteArray(StandardCharsets.UTF_8)
        val output = java.io.ByteArrayOutputStream()
        writeBigEndianInt(output, 3) // Front cover.
        writeBigEndianInt(output, mimeBytes.size)
        output.write(mimeBytes)
        writeBigEndianInt(output, 0) // Empty description.
        writeBigEndianInt(output, 0) // Width unknown.
        writeBigEndianInt(output, 0) // Height unknown.
        writeBigEndianInt(output, 0) // Color depth unknown.
        writeBigEndianInt(output, 0) // Indexed colors unknown.
        writeBigEndianInt(output, image.size)
        output.write(image)
        return output.toByteArray()
    }

    private fun isFrontCoverPicture(data: ByteArray): Boolean {
        // Only replace a structurally valid PICTURE block. Preserve malformed or
        // partially understood metadata instead of silently deleting user data.
        if (data.size < 32) return false
        var offset = 0
        fun readLength(): Long {
            if (offset > data.size - 4) return -1L
            val value = ((data[offset].toLong() and 0xFF) shl 24) or
                ((data[offset + 1].toLong() and 0xFF) shl 16) or
                ((data[offset + 2].toLong() and 0xFF) shl 8) or
                (data[offset + 3].toLong() and 0xFF)
            offset += 4
            return value
        }
        val pictureType = readLength()
        if (pictureType != 3L) return false
        val mimeLength = readLength()
        if (mimeLength < 0L || mimeLength > data.size - offset) return false
        offset += mimeLength.toInt()
        val descriptionLength = readLength()
        if (descriptionLength < 0L || descriptionLength > data.size - offset) return false
        offset += descriptionLength.toInt()
        // Width, height, color depth, indexed-color count and image-data length.
        repeat(4) { if (readLength() < 0L) return false }
        val imageLength = readLength()
        if (imageLength < 0L || imageLength != (data.size - offset).toLong()) return false
        return true
    }

    private fun writeBigEndianInt(output: OutputStream, value: Int) {
        require(value >= 0) { "FLAC picture field is too large." }
        output.write((value ushr 24) and 0xFF)
        output.write((value ushr 16) and 0xFF)
        output.write((value ushr 8) and 0xFF)
        output.write(value and 0xFF)
    }

    private fun buildCommentBlock(comments: List<Pair<String, String>>): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        writeLittleEndianInt(output, VENDOR.toByteArray(StandardCharsets.UTF_8).size)
        output.write(VENDOR.toByteArray(StandardCharsets.UTF_8))
        writeLittleEndianInt(output, comments.size)
        comments.forEach { (key, value) ->
            val bytes = "$key=$value".toByteArray(StandardCharsets.UTF_8)
            writeLittleEndianInt(output, bytes.size)
            output.write(bytes)
        }
        return output.toByteArray()
    }

    private fun writeLittleEndianInt(output: OutputStream, value: Int) {
        output.write(value and 0xFF)
        output.write((value ushr 8) and 0xFF)
        output.write((value ushr 16) and 0xFF)
        output.write((value ushr 24) and 0xFF)
    }

    private fun readFully(input: InputStream, target: ByteArray, message: String) {
        var offset = 0
        while (offset < target.size) {
            val count = input.read(target, offset, target.size - offset)
            when {
                count < 0 -> throw IllegalArgumentException(message)
                count == 0 -> {
                    val one = input.read()
                    if (one < 0) throw IllegalArgumentException(message)
                    target[offset++] = one.toByte()
                }
                else -> offset += count
            }
        }
    }

    private fun copyToSafely(input: InputStream, destination: OutputStream) {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val count = input.read(buffer)
            when {
                count < 0 -> return
                count == 0 -> {
                    val one = input.read()
                    if (one < 0) return
                    destination.write(one)
                }
                else -> destination.write(buffer, 0, count)
            }
        }
    }
}
