package app.oribu.service

import app.oribu.model.ApiSearchResult

class BookSearchService(
    private val googleBooks: GoogleBooksService,
    private val openLibrary: OpenLibraryService,
    private val hardcover: HardcoverService?,
) {
    /** Hardcover is an optional last resort — only runs when the user configured a token. */
    fun searchBooks(query: String): List<ApiSearchResult> =
        firstWithResults(
            { googleBooks.searchBooks(query) },
            { openLibrary.searchBooks(query) },
            { hardcover?.searchBooks(query).orEmpty() },
        )

    fun searchByAuthor(author: String): List<ApiSearchResult> =
        firstWithResults(
            { googleBooks.searchByAuthor(author) },
            { openLibrary.searchBooks(author) },
            { hardcover?.searchBooks(author).orEmpty() },
        )

    fun searchByPublisher(publisher: String): List<ApiSearchResult> = googleBooks.searchByPublisher(publisher)

    companion object {
        /** A source that failed only matters when no other one found anything: then its error is thrown. */
        internal fun <T> firstWithResults(vararg sources: () -> List<T>): List<T> {
            var failure: Throwable? = null
            sources.forEach { source ->
                runCatching(source)
                    .onSuccess { if (it.isNotEmpty()) return it }
                    .onFailure { failure = failure ?: it }
            }
            failure?.let { throw it }
            return emptyList()
        }
    }
}
