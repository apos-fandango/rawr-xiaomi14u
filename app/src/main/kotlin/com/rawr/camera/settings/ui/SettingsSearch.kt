package com.rawr.camera.settings.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.rawr.camera.settings.architecture.OpenSection
import com.rawr.camera.settings.architecture.SettingsDispatch
import com.rawr.camera.settings.model.SettingsSection
import com.rawr.camera.ui.icons.Icons
import com.rawr.camera.ui.icons.rounded.Close
import com.rawr.camera.ui.icons.rounded.Search
import java.util.Locale

// Settings search. The index (SettingsSearchIndexData) is generated at build time from the settings
// sources by the generateSettingsSearchIndex task in app/build.gradle.kts, so added options are found with no
// change here. A result opens its page and highlights the matching row (SettingsRow / SettingsGroup).

internal data class SettingsSearchEntry(
    val title: String,
    val section: SettingsSection,
    /** Pages above the one holding the option, e.g. "RAW development › Denoise". */
    val path: String,
    /** True when the entry is the page itself rather than an option on it. */
    val isPage: Boolean
)

internal val settingsSearchEntries: List<SettingsSearchEntry> by lazy {
    SettingsSearchIndexData.ENTRIES.mapNotNull { row ->
        val section = SettingsSection.entries.firstOrNull { it.name == row[1] } ?: return@mapNotNull null
        SettingsSearchEntry(title = row[0], section = section, path = row[2], isPage = row[0] == section.title)
    }
}

/**
 * Entries whose title and page path hold every word of [query] ("denoise strength" finds Strength on the Denoise
 * page). Matches in the title come first, then titles that start with the query, then pages before options.
 */
internal fun searchSettings(query: String, entries: List<SettingsSearchEntry> = settingsSearchEntries): List<SettingsSearchEntry> {
    val words = query.lowercase(Locale.ROOT).split(' ').filter { it.isNotBlank() }
    if (words.isEmpty()) return emptyList()
    val first = words.first()
    return entries
        .filter { entry -> entry.searchText().let { text -> words.all { it in text } } }
        .sortedWith(
            compareBy<SettingsSearchEntry>(
                { entry -> entry.titleText().let { title -> if (words.all { it in title }) 0 else 1 } },
                { entry -> if (entry.titleText().startsWith(first)) 0 else 1 },
                { if (it.isPage) 0 else 1 },
                { it.title.length }
            )
        )
        .distinctBy { it.title.lowercase(Locale.ROOT) to it.section }
        .take(60)
}

/** The row a search result asked for; rows with this title tint and scroll into view, then it clears. */
private fun SettingsSearchEntry.titleText(): String = title.lowercase(Locale.ROOT)

private fun SettingsSearchEntry.searchText(): String = "${titleText()} $path".lowercase(Locale.ROOT)

internal class SettingsHighlight {
    var title by mutableStateOf<String?>(null)
}

internal val LocalSettingsHighlight = staticCompositionLocalOf<SettingsHighlight?> { null }

@Composable
internal fun SettingsSearchField(query: String, onQueryChange: (String) -> Unit) {
    OutlinedTextField(
        value = query,
        onValueChange = { onQueryChange(it.replace("\n", "")) },
        placeholder = { Text("Search settings") },
        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }) { Icon(Icons.Rounded.Close, contentDescription = "Clear search") }
            }
        },
        singleLine = true,
        shape = RoundedCornerShape(28.dp),
        colors = OutlinedTextFieldDefaults.colors(
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            unfocusedBorderColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        modifier = Modifier.fillMaxWidth().testTag(SettingsTestTags.row("Home", "search"))
    )
}

@Composable
internal fun SettingsSearchResults(query: String, dispatch: SettingsDispatch) {
    val highlight = LocalSettingsHighlight.current
    val results = searchSettings(query)
    // X14U (Dec 13): Help entries as their own group, above the settings (the settings stay next to the field).
    val helpResults = com.rawr.camera.help.HelpEntries.search(query).take(20)
    // Best match last: it sits next to the search field, and the list starts scrolled to the bottom.
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxWidth().widthIn(max = SettingsContentWidth).align(Alignment.TopCenter)
                .verticalScroll(rememberScrollState(), reverseScrolling = true)
                .heightIn(min = maxHeight)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.Bottom
        ) {
        if (helpResults.isNotEmpty()) {
            SettingsGroup("Help") {
                helpResults.forEachIndexed { index, entry ->
                    HelpResultRow(entry, query) {
                        com.rawr.camera.help.HelpNav.openId = entry.id
                        dispatch.invoke(OpenSection(SettingsSection.Help))
                    }
                    if (index != helpResults.lastIndex) SettingDivider()
                }
            }
            if (results.isNotEmpty()) androidx.compose.foundation.layout.Spacer(Modifier.padding(top = 12.dp))
        }
        if (results.isNotEmpty()) {
            if (helpResults.isNotEmpty()) Text(
                "SETTINGS", style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = SettingsRowHorizontalPadding, bottom = 4.dp)
            )
            SettingsGroup {
                results.withIndex().reversed().forEach { (index, entry) ->
                    SettingsRow(
                        title = entry.title,
                        value = entry.path.ifEmpty { "Settings" },
                        testTag = SettingsTestTags.row("Search", "result_$index"),
                        onClick = {
                            highlight?.title = if (entry.isPage) null else entry.title
                            dispatch.invoke(OpenSection(entry.section))
                        }
                    )
                    if (index != 0) SettingDivider()
                }
            }
        }
        Text(
            (results.size + helpResults.size).let { n ->
                if (n == 0) "No results".uppercase() else "$n ${if (n == 1) "Result" else "Results"}".uppercase()
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = SettingsRowHorizontalPadding, top = 8.dp)
        )
        }
    }
}
