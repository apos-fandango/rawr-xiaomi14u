package com.rawr.camera.settings.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.rawr.camera.help.HelpEntries
import com.rawr.camera.help.HelpEntry
import com.rawr.camera.help.HelpNav
import com.rawr.camera.help.HelpTopic
import com.rawr.camera.settings.architecture.OpenSection
import com.rawr.camera.settings.architecture.SettingsDispatch
import com.rawr.camera.ui.icons.Icons
import com.rawr.camera.ui.icons.rounded.Close
import com.rawr.camera.ui.icons.rounded.Search

/**
 * X14U (Dec 13): Settings → Help. Its own search (Help only) above the topics; an open entry shows its tags, text,
 * "Where" and an "Open setting" button. Which entry is open lives in [HelpNav] (the settings search opens entries too).
 */
@Composable
internal fun HelpSettings(dispatch: SettingsDispatch) {
    val open = HelpEntries.byId(HelpNav.openId)
    if (open != null) {
        HelpEntryPage(open, dispatch)
        return
    }
    var query by rememberSaveable { mutableStateOf("") }
    SettingsPageContainer(testTag = "settings_help") {
        HelpSearchField(query) { query = it }
        if (query.isNotBlank()) {
            val results = HelpEntries.search(query)
            if (results.isEmpty()) {
                Text("No results", style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = SettingsRowHorizontalPadding, top = 8.dp))
            } else {
                SettingsGroup {
                    results.forEachIndexed { index, entry ->
                        HelpResultRow(entry, query) { HelpNav.openId = entry.id }
                        if (index != results.lastIndex) SettingDivider()
                    }
                }
            }
        } else {
            HelpTopic.entries.forEach { topic ->
                val items = HelpEntries.all.filter { it.topic == topic }
                if (items.isEmpty()) return@forEach
                SettingsGroup(topic.label) {
                    items.forEachIndexed { index, entry ->
                        SettingsRow(
                            entry.heading,
                            value = entry.tags.firstOrNull()?.lowercase()?.replaceFirstChar { it.uppercase() },
                            testTag = "help_entry_${entry.id}",
                            onClick = { HelpNav.openId = entry.id }
                        )
                        if (index != items.lastIndex) SettingDivider()
                    }
                }
            }
        }
    }
}

@Composable
private fun HelpSearchField(query: String, onQueryChange: (String) -> Unit) {
    OutlinedTextField(
        value = query,
        onValueChange = { onQueryChange(it.replace("\n", "")) },
        placeholder = { Text("Search help") },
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
        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp).testTag("help_search")
    )
}

/** A search result: heading with its tag, then a line of its text around the first match, the words in bold. */
@Composable
internal fun HelpResultRow(entry: HelpEntry, query: String, onClick: () -> Unit) {
    val words = query.lowercase().split(' ').filter { it.isNotBlank() }
    val source = (entry.body + listOfNotNull(entry.where)).joinToString(" ")
    val at = words.mapNotNull { w -> source.lowercase().indexOf(w).takeIf { it >= 0 } }.minOrNull()
    val snippet = if (at == null) entry.body.first().take(90)
    else {
        val start = (at - 30).coerceAtLeast(0)
        (if (start > 0) "…" else "") + source.substring(start, (start + 90).coerceAtMost(source.length)) +
            if (start + 90 < source.length) "…" else ""
    }
    Column(
        Modifier.fillMaxWidth().clickable(onClick = onClick)
            .padding(horizontal = SettingsRowHorizontalPadding, vertical = 10.dp)
            .testTag("help_result_${entry.id}"),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            entry.tags.firstOrNull()?.let {
                Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(end = 6.dp))
            }
            Text(bolded(entry.heading, words), style = MaterialTheme.typography.bodyLarge)
        }
        Text(bolded(snippet, words), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
    }
}

private fun bolded(text: String, words: List<String>): AnnotatedString = buildAnnotatedString {
    val lower = text.lowercase()
    val marks = BooleanArray(text.length)
    words.forEach { w ->
        var i = lower.indexOf(w)
        while (i >= 0 && w.isNotEmpty()) {
            for (k in i until (i + w.length).coerceAtMost(text.length)) marks[k] = true
            i = lower.indexOf(w, i + w.length)
        }
    }
    var i = 0
    while (i < text.length) {
        val bold = marks[i]
        var j = i
        while (j < text.length && marks[j] == bold) j++
        if (bold) withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(text.substring(i, j)) }
        else append(text.substring(i, j))
        i = j
    }
}

@Composable
private fun HelpEntryPage(entry: HelpEntry, dispatch: SettingsDispatch) {
    SettingsPageContainer(testTag = "help_page_${entry.id}") {
        Column(Modifier.fillMaxWidth().padding(horizontal = SettingsRowHorizontalPadding), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (entry.tags.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                (entry.tags + entry.topic.label.uppercase()).distinct().forEach {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                }
            }
            entry.body.forEach { Text(it, style = MaterialTheme.typography.bodyLarge) }
            entry.where?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            entry.link?.let { section ->
                OutlinedButton(
                    onClick = {
                        HelpNav.openId = null
                        dispatch.invoke(OpenSection(section))
                    },
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp).testTag("help_open_setting")
                ) { Text("Open setting") }
            }
        }
    }
}
