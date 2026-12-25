package app.oribu.service.importer

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.util.zip.GZIPInputStream

/** Reads an exported file as text: plain or gzipped (MyAnimeList's), in the encodings spreadsheets save. */
object ImportFile {
    private const val MAX_BYTES = 25 * 1024 * 1024

    fun readText(
        input: InputStream,
        maxBytes: Int = MAX_BYTES,
    ): String {
        val buffered = BufferedInputStream(input)
        buffered.mark(2)
        val gzipped = buffered.read() == 0x1f && buffered.read() == 0x8b
        buffered.reset()
        return decode(
            if (gzipped) {
                try {
                    readLimited(GZIPInputStream(buffered), maxBytes)
                } catch (e: IOException) {
                    throw ImportException(ImportErrorReason.MALFORMED, e)
                }
            } else {
                readLimited(buffered, maxBytes)
            },
        )
    }

    /** The limit is on the unpacked size: a small gzip can hold gigabytes. */
    private fun readLimited(
        input: InputStream,
        maxBytes: Int,
    ): ByteArray {
        val output = ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        while (true) {
            val count = input.read(chunk)
            if (count < 0) return output.toByteArray()
            if (output.size() + count > maxBytes) throw ImportException(ImportErrorReason.TOO_LARGE)
            output.write(chunk, 0, count)
        }
    }

    private fun decode(bytes: ByteArray): String {
        fun startsWith(vararg prefix: Int) = bytes.size >= prefix.size && prefix.indices.all { bytes[it] == prefix[it].toByte() }
        return when {
            startsWith(0xEF, 0xBB, 0xBF) -> String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
            startsWith(0xFF, 0xFE) -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            startsWith(0xFE, 0xFF) -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
            else -> decodeWithoutMark(bytes)
        }
    }

    private fun decodeWithoutMark(bytes: ByteArray): String =
        try {
            Charsets.UTF_8
                .newDecoder()
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: CharacterCodingException) {
            String(bytes, Charset.forName("windows-1252"))
        }
}
