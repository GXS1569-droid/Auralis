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

    fun writeTaggedCopy(
        source: InputStream,
        destination: OutputStream,
        title: String,
        artist: String,
        album: String
    ) {
        val comments = listOf("TITLE" to title, "ARTIST" to artist, "ALBUM" to album)
        comments.forEach { (_, value) ->
            require(value.length <= MAX_COMMENT_BYTES) {
                "Metadata text must be 16,384 characters or fewer."
            }
        }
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
            } else {
                blocks += type to data
            }
        } while (!isLast)

        require(foundStreamInfo) { "The FLAC STREAMINFO block is missing." }
        val commentBlock = buildCommentBlock(comments)
        blocks += 4 to commentBlock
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
