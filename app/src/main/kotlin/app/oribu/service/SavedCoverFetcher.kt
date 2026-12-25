package app.oribu.service

import android.net.Uri
import coil.ImageLoader
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.request.Options
import okio.Path.Companion.toOkioPath
import java.io.File

/** Shows a cover from [CoverStore] when it's there; any other image is left to Coil's own fetchers. */
class SavedCoverFetcher(
    private val file: File,
) : Fetcher {
    override suspend fun fetch(): FetchResult = SourceResult(ImageSource(file.toOkioPath()), mimeType = null, dataSource = DataSource.DISK)

    class Factory : Fetcher.Factory<Uri> {
        override fun create(
            data: Uri,
            options: Options,
            imageLoader: ImageLoader,
        ): Fetcher? = CoverStore.saved(data.toString())?.let { SavedCoverFetcher(it) }
    }
}
