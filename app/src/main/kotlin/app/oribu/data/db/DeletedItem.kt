package app.oribu.data.db

import app.oribu.data.db.entity.ActivityEntity
import app.oribu.data.db.entity.BookQuoteEntity
import app.oribu.data.db.entity.GamePlaythroughEntity
import app.oribu.data.db.entity.MangaReviewEntity
import app.oribu.data.db.entity.MediaDetailsCacheEntity
import app.oribu.data.db.entity.MediaItemEntity
import app.oribu.data.db.entity.MovieListItemEntity
import app.oribu.data.db.entity.SeriesEpisodeEntity

/** An item and everything that was deleted with it, to undo the deletion. */
class DeletedItem(
    val item: MediaItemEntity,
    val details: List<MediaDetailsCacheEntity>,
    val episodes: List<SeriesEpisodeEntity>,
    val reviews: List<MangaReviewEntity>,
    val quotes: List<BookQuoteEntity>,
    val playthroughs: List<GamePlaythroughEntity>,
    val activity: List<ActivityEntity>,
    val listEntries: List<MovieListItemEntity>,
)
