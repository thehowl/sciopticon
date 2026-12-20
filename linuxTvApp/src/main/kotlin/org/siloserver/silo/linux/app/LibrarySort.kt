package org.siloserver.silo.linux.app

import org.siloserver.silo.catalog.sort.CatalogSortField
import org.siloserver.silo.model.settings.DesktopStrings

data class LibrarySort(val key: CatalogSortField? = null, val reversed: Boolean = false) {
    val field get() = key?.wireValue
    val order get() = key?.let { if ((it.defaultOrder == "asc") != reversed) "asc" else "desc" }
    val name get() = if (key == null) "Default" else if (reversed) "Reverse${key.name}" else key.name

    fun label(strings: DesktopStrings): String = if (key == null) strings.sortTitle(null)
        else "${strings.sortTitle(key)} · ${strings.sortDirection(key.directionStyle, order == "asc")}"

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
