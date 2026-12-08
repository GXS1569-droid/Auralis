package com.auralis.music

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FlacVorbisCommentWriterTest {
    @Test
    fun writesVorbisCommentsAndPreservesStreamInfoAndAudioFrames() {
        val streamInfo = ByteArray(34) { it.toByte() }
        val audio = byteArrayOf(0xFF.toByte(), 0xF8.toByte(), 1, 2, 3, 4)
        val source = flacFile(listOf(0 to streamInfo), audio)
        val output = ByteArrayOutputStream()

        FlacVorbisCommentWriter.writeTaggedCopy(
            ByteArrayInputStream(source), output, "AURALIS title", "Artist", "Album"
        )

        val parsed = parseFlac(output.toByteArray())
        assertArrayEquals(streamInfo, parsed.first { it.first == 0 }.second)
        val comments = String(parsed.first { it.first == 4 }.second, StandardCharsets.UTF_8)
        assertTrue(comments.contains("TITLE=AURALIS title"))
        assertTrue(comments.contains("ARTIST=Artist"))
        assertTrue(comments.contains("ALBUM=Album"))
        assertArrayEquals(audio, parsed.second)
    }

    @Test
    fun preservesPictureAndOtherMetadataBlocks() {
        val streamInfo = ByteArray(34)
        val picture = byteArrayOf(1, 2, 3, 4, 5)
        val cueSheet = byteArrayOf(9, 8, 7)
        val output = ByteArrayOutputStream()

        FlacVorbisCommentWriter.writeTaggedCopy(
            ByteArrayInputStream(flacFile(listOf(0 to streamInfo, 6 to picture, 5 to cueSheet), byteArrayOf(11, 12))),
            output, "Title", "Artist", "Album"
        )

        val parsed = parseFlac(output.toByteArray())
        assertArrayEquals(picture, parsed.first { it.first == 6 }.second)
        assertArrayEquals(cueSheet, parsed.first { it.first == 5 }.second)
        assertArrayEquals(byteArrayOf(11, 12), parsed.second)
    }

    @Test
    fun replacesExistingVorbisCommentsWithoutDuplicatingBlock() {
        val oldComments = byteArrayOf(1, 0, 0, 0, 'x'.code.toByte(), 0, 0, 0, 0)
        val output = ByteArrayOutputStream()
        FlacVorbisCommentWriter.writeTaggedCopy(
            ByteArrayInputStream(flacFile(listOf(0 to ByteArray(34), 4 to oldComments), byteArrayOf(7))),
            output, "New", "Artist", "Album"
        )
        val parsed = parseFlac(output.toByteArray())
        assertEquals(1, parsed.count { it.first == 4 })
        assertTrue(String(parsed.first { it.first == 4 }.second, StandardCharsets.UTF_8).contains("TITLE=New"))
        assertArrayEquals(byteArrayOf(7), parsed.second)
    }

    @Test
    fun embedsSelectedJpegAsFlacFrontCoverPictureBlock() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 1, 2, 3)
        val output = ByteArrayOutputStream()
        FlacVorbisCommentWriter.writeTaggedCopy(
            ByteArrayInputStream(flacFile(listOf(0 to ByteArray(34), 6 to byteArrayOf(5, 4, 3)), byteArrayOf(7, 8))),
            output, "Title", "Artist", "Album", jpeg, "image/jpeg"
        )
        val parsed = parseFlac(output.toByteArray())
        assertEquals(2, parsed.count { it.first == 6 })
        assertArrayEquals(byteArrayOf(5, 4, 3), parsed.first { it.first == 6 }.second)
        val picture = parsed.last { it.first == 6 }.second
        assertEquals(3, readBigEndianInt(picture, 0))
        val mimeLength = readBigEndianInt(picture, 4)
        assertEquals("image/jpeg", String(picture, 8, mimeLength, StandardCharsets.UTF_8))
        assertArrayEquals(jpeg, picture.copyOfRange(picture.size - jpeg.size, picture.size))
        assertArrayEquals(byteArrayOf(7, 8), parsed.second)
    }

    @Test
    fun rejectsPictureBlockThatExceedsFlacTwentyFourBitLengthBeforeWriting() {
        val jpeg = ByteArray(16 * 1024 * 1024).also {
            it[0] = 0xFF.toByte()
            it[1] = 0xD8.toByte()
            it[2] = 0xFF.toByte()
        }
        val output = ByteArrayOutputStream()
        try {
            FlacVorbisCommentWriter.writeTaggedCopy(
                ByteArrayInputStream(flacFile(listOf(0 to ByteArray(34)), byteArrayOf(1))),
                output, "Title", "Artist", "Album", jpeg, "image/jpeg"
            )
            throw AssertionError("Expected oversized FLAC picture block to be rejected")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message.orEmpty().contains("24-bit"))
        }
        assertEquals(0, output.size())
    }

    @Test
    fun preservesExistingPicturesAndRejectsMismatchedSelectedArtworkBeforeWriting() {
        val existingPicture = byteArrayOf(4, 3, 2, 1)
        val output = ByteArrayOutputStream()
        try {
            FlacVorbisCommentWriter.writeTaggedCopy(
                ByteArrayInputStream(flacFile(listOf(0 to ByteArray(34), 6 to existingPicture), byteArrayOf(9))),
                output, "Title", "Artist", "Album", byteArrayOf(1, 2, 3), "image/jpeg"
            )
            throw AssertionError("Expected mismatched artwork to be rejected")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message.orEmpty().contains("JPEG"))
        }
        assertEquals(0, output.size())
    }

    private fun readBigEndianInt(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)

    @Test
    fun rejectsInvalidFlacBeforeWritingDestination() {
        val output = ByteArrayOutputStream()
        try {
            FlacVorbisCommentWriter.writeTaggedCopy(
                ByteArrayInputStream("not flac".toByteArray()), output, "Title", "Artist", "Album"
            )
            throw AssertionError("Expected invalid FLAC input to be rejected")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message.orEmpty().contains("not a native FLAC"))
        }
        assertEquals(0, output.size())
    }

    @Test
    fun rejectsOversizedMetadataBeforeConsumingSource() {
        val source = ByteArrayInputStream(flacFile(listOf(0 to ByteArray(34)), byteArrayOf(1, 2)))
        val output = ByteArrayOutputStream()
        try {
            FlacVorbisCommentWriter.writeTaggedCopy(
                source, output, "T".repeat(16 * 1024 + 1), "Artist", "Album"
            )
            throw AssertionError("Expected oversized metadata to be rejected")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message.orEmpty().contains("16,384"))
        }
        assertEquals(0, output.size())
        assertTrue(source.available() > 0)
    }

    private fun flacFile(blocks: List<Pair<Int, ByteArray>>, audio: ByteArray): ByteArray {
        val output = ByteArrayOutputStream()
        output.write(byteArrayOf(0x66, 0x4C, 0x61, 0x43))
        blocks.forEachIndexed { index, (type, data) ->
            output.write((if (index == blocks.lastIndex) 0x80 else 0) or type)
            output.write((data.size ushr 16) and 0xFF)
            output.write((data.size ushr 8) and 0xFF)
            output.write(data.size and 0xFF)
            output.write(data)
        }
        output.write(audio)
        return output.toByteArray()
    }

    private fun parseFlac(bytes: ByteArray): Pair<List<Pair<Int, ByteArray>>, ByteArray> {
        var offset = 4
        val blocks = mutableListOf<Pair<Int, ByteArray>>()
        var last: Boolean
        do {
            val header = bytes[offset++].toInt() and 0xFF
            last = (header and 0x80) != 0
            val type = header and 0x7F
            val length = ((bytes[offset++].toInt() and 0xFF) shl 16) or
                ((bytes[offset++].toInt() and 0xFF) shl 8) or (bytes[offset++].toInt() and 0xFF)
            blocks += type to bytes.copyOfRange(offset, offset + length)
            offset += length
        } while (!last)
        return blocks to bytes.copyOfRange(offset, bytes.size)
    }
}
