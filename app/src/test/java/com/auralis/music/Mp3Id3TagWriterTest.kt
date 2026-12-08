package com.auralis.music

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Mp3Id3TagWriterTest {
    @Test
    fun headerReadMakesProgressWhenSourceBulkReadReturnsZero() {
        val audio = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 1, 2, 3)
        val source = object : java.io.InputStream() {
            private var index = 0
            private var firstBulkRead = true

            override fun read(): Int =
                if (index < audio.size) audio[index++].toInt() and 0xFF else -1

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (firstBulkRead) {
                    firstBulkRead = false
                    return 0
                }
                if (index >= audio.size) return -1
                val count = minOf(length, audio.size - index)
                audio.copyInto(buffer, offset, index, index + count)
                index += count
                return count
            }
        }
        val output = ByteArrayOutputStream()

        Mp3Id3TagWriter.writeTaggedCopy(source, output, "Title", "Artist", "Album")

        val result = output.toByteArray()
        val tagSize = decodeSynchsafe(result, 6)
        assertArrayEquals(audio, result.copyOfRange(10 + tagSize, result.size))
    }

    @Test
    fun payloadCopyMakesProgressWhenSourceBulkReadReturnsZero() {
        val audio = ByteArray(20_000) { (it % 251).toByte() }
        val source = object : java.io.InputStream() {
            private var index = 0
            private var bulkReads = 0
            override fun read(): Int =
                if (index < audio.size) audio[index++].toInt() and 0xFF else -1

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                bulkReads++
                if (bulkReads == 2) return 0
                if (index >= audio.size) return -1
                val count = minOf(length, audio.size - index)
                audio.copyInto(buffer, offset, index, index + count)
                index += count
                return count
            }
        }
        val output = ByteArrayOutputStream()

        Mp3Id3TagWriter.writeTaggedCopy(source, output, "Title", "Artist", "Album")

        val result = output.toByteArray()
        val tagSize = decodeSynchsafe(result, 6)
        assertArrayEquals(audio, result.copyOfRange(10 + tagSize, result.size))
    }

    @Test
    fun writesTitleArtistAlbumFramesAndPreservesAudioPayload() {
        val audio = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 1, 2, 3, 4)
        val output = ByteArrayOutputStream()

        Mp3Id3TagWriter.writeTaggedCopy(
            ByteArrayInputStream(audio), output, "AURALIS Song", "AURALIS Artist", "AURALIS Album"
        )

        val result = output.toByteArray()
        assertEquals("ID3", String(result.copyOfRange(0, 3), StandardCharsets.US_ASCII))
        assertEquals(3, result[3].toInt())
        val tagSize = decodeSynchsafe(result, 6)
        val audioOffset = 10 + tagSize
        assertTrue(String(result, 10, tagSize, StandardCharsets.ISO_8859_1).contains("TIT2"))
        assertTrue(String(result, 10, tagSize, StandardCharsets.ISO_8859_1).contains("TPE1"))
        assertTrue(String(result, 10, tagSize, StandardCharsets.ISO_8859_1).contains("TALB"))
        assertArrayEquals(audio, result.copyOfRange(audioOffset, result.size))
    }

    @Test
    fun embedsValidatedFrontCoverArtworkInApicFrame() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 1, 2, 3)
        val output = ByteArrayOutputStream()

        Mp3Id3TagWriter.writeTaggedCopy(
            ByteArrayInputStream(byteArrayOf(9, 8, 7)),
            output,
            "Title",
            "Artist",
            "Album",
            jpeg,
            "image/jpeg"
        )

        val result = output.toByteArray()
        val tagSize = decodeSynchsafe(result, 6)
        val tag = result.copyOfRange(10, 10 + tagSize)
        assertTrue(String(tag, StandardCharsets.ISO_8859_1).contains("APIC"))
        assertTrue(String(tag, StandardCharsets.ISO_8859_1).contains("image/jpeg"))
        assertTrue(tag.toList().windowed(jpeg.size).any { it == jpeg.toList() })
    }

    @Test
    fun rejectsArtworkWithMismatchedMimeType() {
        try {
            Mp3Id3TagWriter.writeTaggedCopy(
                ByteArrayInputStream(byteArrayOf(1, 2, 3)),
                ByteArrayOutputStream(),
                "Title",
                "Artist",
                "Album",
                byteArrayOf(1, 2, 3),
                "image/jpeg"
            )
            throw AssertionError("Expected invalid artwork to be rejected")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message.orEmpty().contains("JPEG"))
        }
    }

    @Test
    fun embedsPngArtworkAndPreservesOriginalMpegPayload() {
        val png = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            1, 2, 3, 4
        )
        val audio = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 10, 11, 12)
        val output = ByteArrayOutputStream()

        Mp3Id3TagWriter.writeTaggedCopy(
            ByteArrayInputStream(audio),
            output,
            "PNG cover",
            "Artist",
            "Album",
            png,
            "image/png"
        )

        val result = output.toByteArray()
        val tagSize = decodeSynchsafe(result, 6)
        val tag = result.copyOfRange(10, 10 + tagSize)
        val tagText = String(tag, StandardCharsets.ISO_8859_1)
        assertTrue(tagText.contains("APIC"))
        assertTrue(tagText.contains("image/png"))
        assertTrue(tag.toList().windowed(png.size).any { it == png.toList() })
        assertArrayEquals(audio, result.copyOfRange(10 + tagSize, result.size))
    }

    @Test
    fun detectsArtworkMimeTypeFromImageSignatureWhenNotProvided() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 1, 2, 3)
        val output = ByteArrayOutputStream()

        Mp3Id3TagWriter.writeTaggedCopy(
            ByteArrayInputStream(byteArrayOf(4, 5, 6)),
            output,
            "Title",
            "Artist",
            "Album",
            jpeg
        )

        val result = output.toByteArray()
        val tagSize = decodeSynchsafe(result, 6)
        val tag = String(result, 10, tagSize, StandardCharsets.ISO_8859_1)
        assertTrue(tag.contains("image/jpeg"))
    }

    @Test
    fun rejectsInvalidArtworkBeforeWritingAnyDestinationBytes() {
        val output = ByteArrayOutputStream()
        try {
            Mp3Id3TagWriter.writeTaggedCopy(
                ByteArrayInputStream(byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 1, 2)),
                output,
                "Title",
                "Artist",
                "Album",
                byteArrayOf(1, 2, 3),
                "image/jpeg"
            )
            throw AssertionError("Expected invalid artwork to be rejected")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message.orEmpty().contains("JPEG"))
        }
        assertEquals(0, output.size())
    }

    @Test
    fun rejectsOversizedMetadataBeforeConsumingSourceOrWritingOutput() {
        val source = ByteArrayInputStream(byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 1, 2, 3))
        val output = ByteArrayOutputStream()

        try {
            Mp3Id3TagWriter.writeTaggedCopy(
                source,
                output,
                "A".repeat(16 * 1024 + 1),
                "Artist",
                "Album"
            )
            throw AssertionError("Expected oversized metadata to be rejected")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message.orEmpty().contains("16,384"))
        }

        assertEquals(5, source.available())
        assertEquals(0, output.size())
    }

    @Test
    fun replacesExistingId3TagInsteadOfNestingIt() {
        val oldTagBody = byteArrayOf(1, 2, 3, 4)
        val oldHeader = byteArrayOf(
            'I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0,
            0, 0, 0, oldTagBody.size.toByte()
        )
        val audio = byteArrayOf(9, 8, 7)
        val source = oldHeader + oldTagBody + audio
        val output = ByteArrayOutputStream()

        Mp3Id3TagWriter.writeTaggedCopy(ByteArrayInputStream(source), output, "New", "Artist", "Album")

        val result = output.toByteArray()
        val tagSize = decodeSynchsafe(result, 6)
        assertArrayEquals(audio, result.copyOfRange(10 + tagSize, result.size))
        assertFalse(result.toList().windowed(oldTagBody.size).any { it == oldTagBody.toList() })
    }

    @Test
    fun rejectsTruncatedExistingId3TagInsteadOfExportingCorruptAudio() {
        val header = byteArrayOf(
            'I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0,
            0, 0, 0, 8
        )
        val output = ByteArrayOutputStream()

        try {
            Mp3Id3TagWriter.writeTaggedCopy(
                ByteArrayInputStream(header + byteArrayOf(1, 2, 3)),
                output,
                "Title",
                "Artist",
                "Album"
            )
            throw AssertionError("Expected truncated ID3 input to be rejected")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message.orEmpty().contains("truncated"))
        }
        // A corrupt source must not leave a destination that looks like a valid export.
        assertEquals(0, output.size())
    }

    @Test
    fun rejectsUnsupportedExistingId3Version() {
        val header = byteArrayOf(
            'I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 5, 0, 0,
            0, 0, 0, 0
        )

        try {
            Mp3Id3TagWriter.writeTaggedCopy(
                ByteArrayInputStream(header),
                ByteArrayOutputStream(),
                "Title",
                "Artist",
                "Album"
            )
            throw AssertionError("Expected unsupported ID3 version to be rejected")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message.orEmpty().contains("Unsupported ID3 version"))
        }
    }

    @Test
    fun rejectsInvalidSynchsafeSizeHeader() {
        val header = byteArrayOf(
            'I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0,
            0, 0, 0x80.toByte(), 0
        )

        try {
            Mp3Id3TagWriter.writeTaggedCopy(
                ByteArrayInputStream(header),
                ByteArrayOutputStream(),
                "Title",
                "Artist",
                "Album"
            )
            throw AssertionError("Expected invalid synchsafe size to be rejected")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message.orEmpty().contains("synchsafe"))
        }
    }


    @Test
    fun rejectsTruncatedExistingId3HeaderBeforeWritingOutput() {
        val output = ByteArrayOutputStream()
        try {
            Mp3Id3TagWriter.writeTaggedCopy(
                ByteArrayInputStream(byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0)),
                output, "Title", "Artist", "Album"
            )
            throw AssertionError("Expected truncated ID3 header to be rejected")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message.orEmpty().contains("header is truncated"))
        }
        assertEquals(0, output.size())
    }

    @Test
    fun rejectsReservedExistingId3HeaderFlags() {
        val header = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0x10, 0, 0, 0, 0)
        val output = ByteArrayOutputStream()
        try {
            Mp3Id3TagWriter.writeTaggedCopy(ByteArrayInputStream(header), output, "Title", "Artist", "Album")
            throw AssertionError("Expected reserved ID3 flags to be rejected")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message.orEmpty().contains("reserved"))
        }
        assertEquals(0, output.size())
    }

    @Test
    fun rejectsId3v24FooterFlagInsteadOfDroppingFooterSilently() {
        val header = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 4, 0, 0x10, 0, 0, 0, 0)
        val output = ByteArrayOutputStream()
        try {
            Mp3Id3TagWriter.writeTaggedCopy(ByteArrayInputStream(header), output, "Title", "Artist", "Album")
            throw AssertionError("Expected footer-tag replacement to be rejected")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message.orEmpty().contains("footer"))
        }
        assertEquals(0, output.size())
    }


    @Test
    fun rejectsUnknownExistingId3Revision() {
        val header = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 4, 1, 0, 0, 0, 0, 0)
        val output = ByteArrayOutputStream()
        try {
            Mp3Id3TagWriter.writeTaggedCopy(ByteArrayInputStream(header), output, "Title", "Artist", "Album")
            throw AssertionError("Expected unknown ID3 revision to be rejected")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message.orEmpty().contains("Unsupported ID3 version"))
        }
        assertEquals(0, output.size())
    }


    @Test
    fun replacesSupportedId3v22AndId3v24HeadersWithoutLosingAudioPayload() {
        val audio = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 21, 22, 23)
        for (version in listOf(2, 4)) {
            val oldBody = byteArrayOf(5, 4, 3, 2)
            val header = byteArrayOf(
                'I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(),
                version.toByte(), 0, 0, 0, 0, 0, oldBody.size.toByte()
            )
            val output = ByteArrayOutputStream()
            Mp3Id3TagWriter.writeTaggedCopy(
                ByteArrayInputStream(header + oldBody + audio),
                output,
                "Updated",
                "Artist",
                "Album"
            )
            val result = output.toByteArray()
            val newTagSize = decodeSynchsafe(result, 6)
            assertArrayEquals(audio, result.copyOfRange(10 + newTagSize, result.size))
        }
    }

    private fun decodeSynchsafe(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0x7F) shl 21) or
            ((bytes[offset + 1].toInt() and 0x7F) shl 14) or
            ((bytes[offset + 2].toInt() and 0x7F) shl 7) or
            (bytes[offset + 3].toInt() and 0x7F)
}
