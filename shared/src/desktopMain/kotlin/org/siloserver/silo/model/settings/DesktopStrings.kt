package org.siloserver.silo.model.settings

import org.siloserver.silo.catalog.filter.CatalogFacet
import org.siloserver.silo.catalog.sort.CatalogSortDirectionStyle
import org.siloserver.silo.catalog.sort.CatalogSortField
import org.siloserver.silo.model.section.ResolvedSection
import org.siloserver.silo.network.apiv2.Problem
import java.util.Locale
import java.util.Properties

/** Sciopticon's subset of the Silo string catalog, selected independently of media languages. */
class DesktopStrings private constructor(val tag: String) {
    val rtl = tag == "ar" || tag == "he"
    private val messages = Properties().apply {
        DesktopStrings::class.java.getResourceAsStream("/sciopticon/i18n/$tag.properties")!!
            .bufferedReader().use { load(it) }
    }

    operator fun get(key: String): String = messages.getProperty(key) ?: english.messages.getProperty(key)
        ?: error("Unknown message: $key")

    fun sortTitle(field: CatalogSortField?): String = when (field) {
        null -> get("library_direction_default")
        CatalogSortField.DateAdded -> get("catalog_sort_added")
        CatalogSortField.ReleaseDate -> get("catalog_sort_released")
        else -> get("catalog_sort_${field.name.replaceFirstChar { it.lowercaseChar() }}")
    }

    fun sortDirection(style: CatalogSortDirectionStyle, ascending: Boolean): String = get(when (style) {
        CatalogSortDirectionStyle.Alphabetical -> if (ascending) "library_direction_az" else "library_direction_za"
        CatalogSortDirectionStyle.Chronological -> if (ascending) "library_direction_oldest" else "library_direction_newest"
        CatalogSortDirectionStyle.Length -> if (ascending) "library_direction_shortest" else "library_direction_longest"
        CatalogSortDirectionStyle.Magnitude -> if (ascending) "library_direction_lowest" else "library_direction_highest"
        CatalogSortDirectionStyle.Count -> if (ascending) "library_direction_fewest" else "library_direction_most"
    })

    fun facetName(facet: CatalogFacet): String = when (facet) {
        CatalogFacet.Genre -> get("filters_facet_genres")
        CatalogFacet.SeriesName -> get("filters_facet_series")
        else -> get("filters_facet_${facet.name.replaceFirstChar { it.lowercaseChar() }}")
    }

    fun facetValue(facet: CatalogFacet, value: String): String = when (facet) {
        CatalogFacet.WatchStatus, CatalogFacet.DynamicRange -> messages.getProperty("filters_value_$value", value)
        CatalogFacet.Decade -> get("filters_decade").replace(SLOT, value)
        CatalogFacet.AudioLanguage, CatalogFacet.SubtitleLanguage, CatalogFacet.OriginalLanguage ->
            if (value == "und") get("detail_unknown")
            else Locale.forLanguageTag(value).getDisplayName(Locale.forLanguageTag(tag)).ifBlank { value }
        else -> value
    }

    // Only Silo's own row names carry keys. The catalog has at most one
    // argument per row. A custom name or newer format stays as received.
    fun sectionTitle(title: String, key: String?, args: Map<String, String>?): String {
        if (key == null || !key.startsWith("home.section.")) return title
        val text = messages.getProperty(key.replace('.', '_')) ?: return title
        if (SLOT !in text) return if (args.isNullOrEmpty()) text else title
        val value = args?.values?.singleOrNull() ?: return title
        if (!rtl) return text.replace(SLOT, value)
        // The row is anchored on the left. Read the sentence right to left,
        // leaving the title or library name in its own direction.
        return "\u2067" + text.replace(SLOT, "\u2068$value\u2069") + "\u2069"
    }

    fun localized(row: ResolvedSection): ResolvedSection {
        val title = sectionTitle(row.title, row.titleKey, row.titleArgs)
        return if (title == row.title) row else row.copy(title = title)
    }

    /** Keep the server's own detail unless the catalog has a translation. */
    fun problem(problem: Problem): String? {
        if (tag == AppLanguage.DEFAULT) return null
        fun translated(key: String) = messages.getProperty(key)?.takeUnless { it == english.messages.getProperty(key) }
        return problem.errors.firstNotNullOfOrNull { translated("error_field_${it.code}") }
            ?: translated("error_${problem.code}")
    }

    companion object {
        private const val SLOT = "%1\$s"
        val languages = listOf(
            "en", "ar", "bg", "ca", "cs", "da", "de", "el", "es", "et", "fi", "fr", "he",
            "hi", "hr", "hu", "id", "it", "ja", "ko", "lt", "lv", "ms", "nb", "nl", "pl",
            "pt-BR", "pt-PT", "ro", "ru", "sk", "sl", "sv", "th", "tr", "uk", "vi", "zh-Hans", "zh-Hant",
        )
        private val english by lazy { DesktopStrings(AppLanguage.DEFAULT) }

        fun forLanguage(choice: String?, system: String = Locale.getDefault(Locale.Category.DISPLAY).toLanguageTag()): DesktopStrings {
            val tag = AppLanguage.match(listOfNotNull(choice, system), languages)
            return if (tag == null || tag == AppLanguage.DEFAULT) english else DesktopStrings(tag)
        }

        fun languageName(tag: String): String {
            val locale = Locale.forLanguageTag(tag)
            return locale.getDisplayName(locale).ifBlank { tag }.replaceFirstChar { it.titlecase(locale) }
        }
    }
}
