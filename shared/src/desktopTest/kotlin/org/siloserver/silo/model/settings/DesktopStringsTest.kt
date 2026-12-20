package org.siloserver.silo.model.settings

import org.siloserver.silo.catalog.filter.CatalogFacet
import org.siloserver.silo.catalog.filter.facetOptionPairs
import org.siloserver.silo.catalog.sort.CatalogSortField
import org.siloserver.silo.model.section.ResolvedSection
import org.siloserver.silo.network.apiv2.Problem
import org.siloserver.silo.network.apiv2.ProblemError
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class DesktopStringsTest {
    @Test
    fun shippedCatalogsHaveTheSameKeysAndArguments() {
        fun read(tag: String) = Properties().apply {
            DesktopStrings::class.java.getResourceAsStream("/sciopticon/i18n/$tag.properties")!!
                .bufferedReader().use { load(it) }
        }
        val source = read("en")
        for (tag in DesktopStrings.languages) {
            val strings = DesktopStrings.forLanguage(tag)
            assertEquals(tag, strings.tag)
            assertTrue(DesktopStrings.languageName(tag).isNotBlank())
            assertEquals(source.keys, read(tag).keys, tag)
            for (key in source.stringPropertyNames()) {
                val value = strings[key]
                assertTrue(value.isNotBlank(), "$tag $key")
                assertEquals("%1\$s" in source.getProperty(key), "%1\$s" in value, "$tag $key")
                assertFalse('%' in value.replace("%1\$s", ""), "$tag $key")
            }
        }
    }

    @Test
    fun storedLanguagePrecedesTheDisplayAndNeverSelectsAnUnshippedCatalog() {
        assertEquals("es", DesktopStrings.forLanguage("es-MX", "de").tag)
        assertEquals("pt-PT", DesktopStrings.forLanguage(null, "pt-PT").tag)
        assertEquals("zh-Hant", DesktopStrings.forLanguage("xx", "zh-TW").tag)
        assertEquals("en", DesktopStrings.forLanguage(null, "und").tag)
    }

    @Test
    fun everySortAndFilterHasALabelAndCustomValuesStayLiteral() {
        val strings = DesktopStrings.forLanguage("es")
        for (field in CatalogSortField.entries) {
            assertTrue(strings.sortTitle(field).isNotBlank())
            assertFalse(strings.sortDirection(field.directionStyle, true) == strings.sortDirection(field.directionStyle, false))
        }
        for (facet in CatalogFacet.entries) {
            assertTrue(strings.facetName(facet).isNotBlank())
            if (facet.hasFixedVocabulary && facet != CatalogFacet.Decade) {
                for ((value, _) in facetOptionPairs(facet, null)) {
                    assertEquals(strings["filters_value_$value"], strings.facetValue(facet, value))
                }
            }
        }
        assertEquals("Fecha de estreno", strings.sortTitle(CatalogSortField.ReleaseDate))
        assertEquals("Años 1990", strings.facetValue(CatalogFacet.Decade, "1990"))
        assertEquals("En curso", strings.facetValue(CatalogFacet.WatchStatus, "inProgress"))
        assertEquals("inProgress", strings.facetValue(CatalogFacet.SeriesName, "inProgress"))
        assertEquals("future", strings.facetValue(CatalogFacet.WatchStatus, "future"))
    }

    @Test
    fun translatedFieldErrorsTakePrecedenceAndUnknownProblemsKeepServerDetail() {
        val strings = DesktopStrings.forLanguage("fr")
        val problem = Problem("https://siloserver.org/docs/api/v2/problems/invalid_cursor", "Reload", 400, "List changed")
        assertNull(DesktopStrings.forLanguage("en").problem(problem))
        assertNull(strings.problem(problem.copy(type = "new_error")))
        val unknown = ProblemError("query.cursor", "new_field_error")
        assertEquals(strings["error_invalid_cursor"], strings.problem(problem.copy(errors = listOf(unknown))))
        assertEquals("Ce champ est obligatoire.", strings.problem(problem.copy(errors = listOf(
            unknown, ProblemError("query.cursor", "required"), ProblemError("query.limit", "invalid"),
        ))))
    }

    @Test
    fun sectionArgumentsStayLiteralAndWrongOrMissingKeysKeepTheSuppliedTitle() {
        val strings = DesktopStrings.forLanguage("fr")
        val row = ResolvedSection("1", "recently_added", "Our picks")
        assertSame(row, strings.localized(row))
        val named = row.copy(titleKey = "home.section.recentlyAddedIn")
        assertSame(named, strings.localized(named))
        val args = mapOf("library" to "50% %1\$s")
        assertEquals("Ajouts récents dans 50% %1\$s", strings.localized(named.copy(titleArgs = args)).title)
        assertEquals("Reprendre l’écoute", strings.sectionTitle(row.title, "home.section.continueListening", null))
        for (key in listOf("home.section.unknown", "topBar.home", "home.section.continueListening")) {
            val invalid = row.copy(titleKey = key, titleArgs = args)
            assertSame(invalid, strings.localized(invalid))
        }
        assertEquals(row.title, strings.sectionTitle(row.title, named.titleKey, args + ("extra" to "value")))
        for (tag in listOf("ar", "he")) {
            val title = DesktopStrings.forLanguage(tag).sectionTitle(row.title, named.titleKey, mapOf("library" to "Film"))
            assertTrue(title.startsWith('\u2067') && title.endsWith('\u2069'))
            assertTrue("\u2068Film\u2069" in title)
        }
    }
}
