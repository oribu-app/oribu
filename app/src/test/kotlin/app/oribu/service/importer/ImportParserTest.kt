package app.oribu.service.importer

import app.oribu.model.MediaStatus
import app.oribu.model.MediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

class ImportParserTest {
    private fun reason(block: () -> Unit) = assertThrows(ImportException::class.java) { block() }.reason

    @Test
    fun `reads MyAnimeList entries`() {
        val parsed =
            ImportParser.parse(
                """
                <?xml version="1.0" encoding="UTF-8" ?>
                <!-- made by MyAnimeList -->
                <myanimelist>
                  <myinfo><user_export_type>1</user_export_type></myinfo>
                  <anime>
                    <series_animedb_id>1</series_animedb_id>
                    <series_title><![CDATA[Cowboy Bebop & Co]]></series_title>
                    <my_watched_episodes>26</my_watched_episodes>
                    <my_start_date>0000-00-00</my_start_date>
                    <my_finish_date>2020-03-04</my_finish_date>
                    <my_score>9</my_score>
                    <my_status>Completed</my_status>
                    <my_rewatching>0</my_rewatching>
                  </anime>
                  <manga>
                    <manga_mangadb_id>2</manga_mangadb_id>
                    <manga_title><![CDATA[Berserk]]></manga_title>
                    <my_read_chapters>0</my_read_chapters>
                    <my_score>0</my_score>
                    <my_status>On-Hold</my_status>
                  </manga>
                </myanimelist>
                """.trimIndent(),
            )
        val (anime, manga) = parsed.entries
        assertEquals("Cowboy Bebop & Co", anime.title)
        assertEquals(MediaStatus.WATCHED, anime.status)
        assertEquals(4.5, anime.rating)
        assertEquals(26, anime.progress)
        assertNull(anime.startDate)
        assertEquals(ImportParser.date("2020-03-04"), anime.completionDate)
        assertEquals(ImportIdType.MAL_MANGA, manga.idType)
        assertEquals(MediaStatus.ON_HOLD, manga.status)
        assertNull(manga.rating)
        assertNull(manga.progress)
    }

    @Test
    fun `refuses files that can't be trusted`() {
        val entity = "<!DOCTYPE x [<!ENTITY a SYSTEM \"file:///etc/hosts\">]><myanimelist/>"
        assertEquals(ImportErrorReason.MALFORMED, reason { ImportParser.parse(entity) })
        assertEquals(ImportErrorReason.MALFORMED, reason { ImportParser.parse("<myanimelist><anime>") })
        assertEquals(ImportErrorReason.UNKNOWN_FORMAT, reason { ImportParser.parse("<html></html>") })
        assertEquals(ImportErrorReason.UNKNOWN_FORMAT, reason { ImportParser.parse("a,b\n1,2") })
        assertEquals(ImportErrorReason.MALFORMED, reason { ImportParser.parse("Title,Exclusive Shelf\n\"open,read") })
    }

    @Test
    fun `reads Goodreads books with quoted fields and its own ISBN format`() {
        val parsed =
            ImportParser.parse(
                "Title,ISBN,ISBN13,My Rating,Date Read,Date Added,Exclusive Shelf,My Review\r\n" +
                    "\"Good, \"\"quoted\"\"\",\"=\"\"0439023483\"\"\",\"=\"\"\"\"\",4,2021/05/06,2021/01/02,read," +
                    "\"One<br/>two\nthree\"\r\n" +
                    "No code,,,0,,2021/01/02,to-read,\r\n" +
                    "Again,,9780439023481,0,,,to-read,\r\n",
            )
        val book = parsed.entries.single()
        assertEquals("Good, \"quoted\"", book.title)
        assertEquals("9780439023481", book.id)
        assertEquals(4.0, book.rating)
        assertEquals("One\ntwo\nthree", book.review)
        assertEquals(
            listOf(PendingEntry("No code", ImportIssue.MISSING_ID), PendingEntry("Again", ImportIssue.REPEATED_IN_FILE)),
            parsed.pending,
        )
    }

    @Test
    fun `reads IMDb ratings and lists`() {
        val parsed =
            ImportParser.parse(
                "Const,Your Rating,Date Rated,Title,Title Type\n" +
                    "tt0111161,10,2019-01-01,Shawshank,Movie\n" +
                    "tt0903747,,,Breaking Bad,TV Series\n" +
                    "tt0959621,9,2019-01-01,Pilot,TV Episode\n",
            )
        assertEquals(listOf(MediaStatus.WATCHED, MediaStatus.QUEUED), parsed.entries.map { it.status })
        assertEquals(listOf(MediaType.MOVIE, MediaType.SERIES), parsed.entries.map { it.type })
        assertEquals(listOf(PendingEntry("Pilot", ImportIssue.UNSUPPORTED_TYPE)), parsed.pending)
    }

    @Test
    fun `only valid ISBNs count`() {
        assertEquals("9788535914849", ImportParser.isbn13("978-85-359-1484-9"))
        assertNull(ImportParser.isbn13("9788535914840"))
        assertNull(ImportParser.isbn13("a97885359b14849"))
    }

    @Test
    fun `unpacks gzip up to the limit and detects the encoding`() {
        val output = ByteArrayOutputStream()
        GZIPOutputStream(output).use { it.write("ação".toByteArray()) }
        val packed = output.toByteArray()
        assertEquals("ação", ImportFile.readText(packed.inputStream()))
        assertEquals("ação", ImportFile.readText("ação".toByteArray(charset("windows-1252")).inputStream()))
        assertEquals("ação", ImportFile.readText((byteArrayOf(-1, -2) + "ação".toByteArray(Charsets.UTF_16LE)).inputStream()))
        assertEquals(ImportErrorReason.TOO_LARGE, reason { ImportFile.readText(packed.inputStream(), maxBytes = 3) })
    }
}
