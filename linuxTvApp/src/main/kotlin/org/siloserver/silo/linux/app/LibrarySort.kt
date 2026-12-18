package org.siloserver.silo.linux.app

import org.siloserver.silo.catalog.sort.CatalogSortDirectionStyle
import org.siloserver.silo.catalog.sort.CatalogSortField

data class LibrarySort(val key: CatalogSortField? = null, val reversed: Boolean = false) {
    val field get() = key?.wireValue
    val order get() = key?.let { if ((it.defaultOrder == "asc") != reversed) "asc" else "desc" }
    val name get() = if (key == null) "Default" else if (reversed) "Reverse${key.name}" else key.name

    val title get() = when (key) {
        null -> "Server order"
        CatalogSortField.Title -> "Title"
        CatalogSortField.DateAdded -> "Date added"
        CatalogSortField.ReleaseDate -> "Release date"
        CatalogSortField.LatestEpisodeAirDate -> "Last air date"
        CatalogSortField.LatestEpisodeAdded -> "Latest episode added"
        CatalogSortField.Year -> "Year"
        CatalogSortField.ContentRating -> "Content rating"
        CatalogSortField.Duration -> "Duration"
        CatalogSortField.ImdbRating -> "IMDb rating"
        CatalogSortField.TmdbRating -> "TMDB rating"
        CatalogSortField.RtCriticRating -> "Rotten Tomatoes critics"
        CatalogSortField.RtAudienceRating -> "Rotten Tomatoes audience"
        CatalogSortField.Resolution -> "Resolution"
        CatalogSortField.Bitrate -> "Bitrate"
        CatalogSortField.Progress -> "Progress"
        CatalogSortField.DateViewed -> "Last viewed"
        CatalogSortField.Plays -> "Plays"
        CatalogSortField.Author -> "Author"
        CatalogSortField.Narrator -> "Narrator"
        CatalogSortField.Series -> "Series"
    }

    val direction get(): String {
        val asc = order == "asc"
        return when (key?.directionStyle) {
            null -> ""
            CatalogSortDirectionStyle.Alphabetical -> if (asc) "A–Z" else "Z–A"
            CatalogSortDirectionStyle.Chronological -> if (asc) "Oldest first" else "Newest first"
            CatalogSortDirectionStyle.Length -> if (asc) "Shortest first" else "Longest first"
            CatalogSortDirectionStyle.Magnitude -> if (asc) "Lowest first" else "Highest first"
            CatalogSortDirectionStyle.Count -> if (asc) "Fewest first" else "Most first"
        }
    }

    val label get() = if (key == null) title else "$title · $direction"

    companion object {
        val Default = LibrarySort()
        fun restore(saved: String?): LibrarySort = when (saved) {
            "Newest" -> LibrarySort(CatalogSortField.Year)
            "Oldest" -> LibrarySort(CatalogSortField.Year, true)
            "Recent" -> LibrarySort(CatalogSortField.DateAdded)
            null -> Default
            else -> CatalogSortField.entries.firstOrNull { it.name == saved.removePrefix("Reverse") }
                ?.let { LibrarySort(it, saved.startsWith("Reverse")) } ?: Default
        }
    }
}