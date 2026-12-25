package app.oribu.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class WikipediaServiceTest {
    private val wikipedia = WikipediaService()

    @Test
    fun `the article is in the app's language, or else in English`() {
        val both = "pt:Jogo: O Retorno|en:Game: The Return"
        assertEquals("pt" to "Jogo: O Retorno", wikipedia.pickArticle(both, "pt"))
        assertEquals("en" to "Game: The Return", wikipedia.pickArticle(both, "fr"))
        assertEquals("en" to "Game", wikipedia.pickArticle("en:Game", "pt"))
        assertEquals("pt" to "Jogo", wikipedia.pickArticle("pt:Jogo", "en"))
        assertNull(wikipedia.pickArticle("", "pt"))
    }

    @Test
    fun `an introduction is read`() {
        assertEquals("A game.", wikipedia.parse("""{"query":{"pages":[{"title":"Game","extract":"A game.\n"}]}}"""))
    }

    @Test
    fun `a deleted article is not an error, a refusal is`() {
        assertNull(wikipedia.parse("""{"query":{"pages":[{"title":"Game","missing":true}]}}"""))
        assertThrows(IOException::class.java) { wikipedia.parse("""{"error":{"code":"ratelimited"}}""") }
    }

    @Test
    fun `the link to the article escapes its title`() {
        assertEquals("https://en.wikipedia.org/wiki/What_If%3F", wikipedia.articleUrl("en", "What If?").toString())
    }
}
