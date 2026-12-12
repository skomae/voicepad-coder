@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.voicepad.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voicepad.app.coder.CoderController
import com.voicepad.app.coder.Direction
import com.voicepad.app.coder.PromptGroup
import com.voicepad.app.coder.PromptLibrary
import com.voicepad.app.coder.PromptRow
import kotlin.math.roundToInt

/**
 * The prompt library: every note, searchable, with the pinned ones kept as
 * saved prompts and grouped by tag. A row can be used as the next idea, sent
 * straight to the agent, or imported into the project's direction; a long
 * press edits its tags and the handle drags it up or down its tag group.
 */
@Composable
internal fun PromptLibrarySheet(
    controller: CoderController,
    state: CoderController.UiState,
    importFor: String? = null,
    onDismiss: () -> Unit,
) {
    val lib = state.prompts
    var query by remember { mutableStateOf("") }
    var tag by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<PromptRow?>(null) }

    // Notes are written to disk as they change; read them again for the sheet.
    LaunchedEffect(Unit) { controller.refreshPrompts() }
    // A library is a list: open it fully, not at the M3 half-height peek.
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    fun use(text: String) { controller.usePromptAsIdea(text); onDismiss() }
    fun send(text: String) { controller.sendPromptNow(text); onDismiss() }
    fun importNote(text: String, title: String) { controller.importToDirection(title, text); onDismiss() }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = CoderPanel, sheetState = sheetState) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.94f).padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionLabel(if (importFor != null) "import to direction" else "prompts")
                Spacer(Modifier.width(8.dp))
                MonoLine("${lib.rows.size} notes", size = 9)
                Spacer(Modifier.weight(1f))
                if (importFor != null) MonoLine("→ ${importFor}", size = 9, color = CoderPurple)
                IconButtonCompact("Close", Icons.Default.Close, onDismiss)
            }
            if (importFor != null) {
                Text(
                    "Pick a note: it is appended to ${importFor}'s direction under '## from: <title>, <date>'. Nothing already written is replaced.",
                    color = CoderDim,
                    fontSize = 10.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            Spacer(Modifier.height(8.dp))

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("search every note…", color = CoderDim, fontSize = 12.sp) },
                leadingIcon = { Icon(Icons.Default.Search, null, tint = CoderDim, modifier = Modifier.size(16.dp)) },
                trailingIcon = if (query.isNotEmpty()) {
                    { IconButtonCompact("Clear search", Icons.Default.Close) { query = "" } }
                } else null,
                singleLine = true,
                textStyle = TextStyle(color = CoderText, fontSize = 13.sp),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))

            val tags = lib.allTags()
            if (tags.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TagChip("all", tag == null) { tag = null }
                    tags.forEach { name -> TagChip(name, tag == name) { tag = if (tag == name) null else name } }
                }
                Spacer(Modifier.height(6.dp))
            }

            if (query.isNotBlank()) {
                val results = lib.search(query).filter { row -> tag == null || tag in row.tags }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionLabel(if (results.size == 1) "1 match" else "${results.size} matches")
                    Spacer(Modifier.width(6.dp))
                    if (results.any { it.pinned }) MonoLine("pinned first", size = 9)
                }
                if (results.isEmpty()) {
                    EmptyLine("No note matches “${query.trim()}”.", Modifier.padding(top = 10.dp))
                } else {
                    LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(results, key = { it.id }) { row ->
                            PromptRowView(
                                row = row,
                                pinnedFirst = true,
                                onUse = { use(row.text) },
                                onSend = { send(row.text) },
                                onImport = { importNote(row.text, row.title) },
                                onLongPress = { editing = row },
                            )
                        }
                    }
                }
            } else {
                val groups: List<PromptGroup> = lib.groups().filter { tag == null || it.tag == tag }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionLabel("saved prompts")
                    Spacer(Modifier.width(6.dp))
                    MonoLine("${lib.rows.count { it.pinned }} pinned", size = 9)
                    Spacer(Modifier.weight(1f))
                    MonoLine("drag to reorder", size = 9)
                }
                if (groups.isEmpty()) {
                    EmptyLine(
                        if (lib.rows.none { it.pinned }) "Nothing pinned yet. Pin a note on the notes screen and it becomes a saved prompt."
                        else "No saved prompt carries that tag.",
                        Modifier.padding(top = 10.dp),
                    )
                } else {
                    LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        groups.forEach { group ->
                            item(key = "tag-${group.tag}") { TagHeader(group) }
                            items(group.rows, key = { it.id }) { row ->
                                PromptRowView(
                                    row = row,
                                    onUse = { use(row.text) },
                                    onSend = { send(row.text) },
                                    onImport = { importNote(row.text, row.title) },
                                    onLongPress = { editing = row },
                                    onMove = { steps ->
                                        val index = group.rows.indexOfFirst { it.id == row.id }
                                        val target = group.rows.getOrNull((index + steps).coerceIn(0, group.rows.lastIndex))
                                        if (target != null && target.id != row.id) {
                                            controller.reorderPrompts(row.id, target.id, group.tag)
                                        }
                                    },
                                )
                            }
                        }
                        item(key = "sheet-tail") { Spacer(Modifier.height(24.dp)) }
                    }
                }
            }
        }
    }

    editing?.let { row ->
        TagEditorDialog(
            row = row,
            allTags = lib.allTags(),
            onDismiss = { editing = null },
            onSave = { tags -> editing = null; controller.setPromptTags(row.id, tags) },
        )
    }
}

@Composable
private fun TagHeader(group: PromptGroup) {
    Row(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (group.tag == PromptLibrary.UNTAGGED) "#untagged" else "#${group.tag}",
            color = CoderText.copy(alpha = 0.85f),
            fontSize = 11.sp,
            fontFamily = Mono,
            letterSpacing = 0.4.sp,
        )
        Spacer(Modifier.width(6.dp))
        MonoLine("${group.rows.size}", size = 9)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PromptRowView(
    row: PromptRow,
    pinnedFirst: Boolean = false,
    onUse: () -> Unit,
    onSend: () -> Unit,
    onImport: () -> Unit,
    onLongPress: () -> Unit,
    onMove: ((Int) -> Unit)? = null,
) {
    val density = LocalDensity.current
    val step = with(density) { 42.dp.toPx() }
    var dragged by remember(row.id) { mutableFloatStateOf(0f) }

    Surface(
        color = CoderInk,
        shape = RoundedCornerShape(8.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, CoderLine),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.combinedClickable(
                onClick = onUse,
                onLongClick = onLongPress,
                onClickLabel = "use as idea",
                onLongClickLabel = "edit tags",
            ).padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Top,
        ) {
            if (onMove != null) {
                Box(
                    Modifier
                        .size(24.dp)
                        .pointerInput(row.id, step) {
                            detectDragGestures(
                                onDragStart = { dragged = 0f },
                                onDrag = { change, amount -> change.consume(); dragged += amount.y },
                                onDragEnd = {
                                    val steps = (dragged / step).roundToInt()
                                    if (steps != 0) onMove(steps)
                                    dragged = 0f
                                },
                                onDragCancel = { dragged = 0f },
                            )
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Default.DragHandle, "Drag to reorder", tint = CoderDim.copy(alpha = 0.7f), modifier = Modifier.size(15.dp))
                }
            }
            Column(Modifier.weight(1f).padding(start = if (onMove != null) 2.dp else 4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (row.pinned) {
                        Icon(Icons.Default.PushPin, "pinned", tint = CoderPurple, modifier = Modifier.size(11.dp))
                        Spacer(Modifier.width(5.dp))
                    }
                    Text(
                        row.title,
                        color = CoderText,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                Text(
                    row.text,
                    color = CoderDim,
                    fontSize = 10.sp,
                    fontFamily = Mono,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                    if (row.tags.isNotEmpty()) {
                        Text(
                            row.tags.joinToString(" ") { "#$it" },
                            color = CoderDim.copy(alpha = 0.8f),
                            fontSize = 9.sp,
                            fontFamily = Mono,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Spacer(Modifier.weight(1f))
                    RowAction("use", onUse)
                    RowAction("send", onSend)
                    RowAction("import", onImport, accent = if (pinnedFirst) CoderDim else CoderPurple)
                }
            }
        }
    }
}

@Composable
private fun RowAction(label: String, onClick: () -> Unit, accent: androidx.compose.ui.graphics.Color = CoderDim) {
    Text(
        label,
        color = accent,
        fontSize = 10.sp,
        fontFamily = Mono,
        modifier = Modifier
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 4.dp),
    )
}

@Composable
private fun TagChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) CoderPurple.copy(alpha = 0.18f) else CoderPanelRaised,
        border = androidx.compose.foundation.BorderStroke(1.dp, if (selected) CoderPurple.copy(alpha = 0.6f) else CoderLine),
        onClick = onClick,
    ) {
        Text(
            label,
            color = if (selected) CoderPurple else CoderDim,
            fontSize = 10.sp,
            fontFamily = Mono,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun IconButtonCompact(description: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    androidx.compose.material3.IconButton(onClick = onClick, modifier = Modifier.size(30.dp)) {
        Icon(icon, description, tint = CoderDim, modifier = Modifier.size(15.dp))
    }
}

// ------------------------------------------------------------ tag editor

@Composable
private fun TagEditorDialog(
    row: PromptRow,
    allTags: List<String>,
    onDismiss: () -> Unit,
    onSave: (List<String>) -> Unit,
) {
    var selected by remember(row.id) { mutableStateOf(row.tags.toSet()) }
    var fresh by remember(row.id) { mutableStateOf("") }
    val known = (allTags + row.tags).distinct()
    val newTags = fresh.split(',').map { PromptLibrary.normalizeTag(it) }.filter { it.isNotEmpty() }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CoderPanel,
        title = { Text("tags · ${row.title}", color = CoderText, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                MonoLine("A tag groups saved prompts; the first tag is the group.", size = 9, maxLines = 2)
                Spacer(Modifier.height(8.dp))
                if (known.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        known.chunked(3).forEach { chunk ->
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                chunk.forEach { tag ->
                                    TagChip(tag, tag in selected) {
                                        selected = if (tag in selected) selected - tag else selected + tag
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                }
                OutlinedTextField(
                    value = fresh,
                    onValueChange = { fresh = it },
                    label = { Text("new tag (comma-separated)", color = CoderDim, fontSize = 10.sp) },
                    singleLine = true,
                    textStyle = TextStyle(color = CoderText, fontSize = 12.sp, fontFamily = Mono),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave((selected + newTags).toList()) }) {
                Text("save tags", color = CoderPurple)
            }
        },
        dismissButton = {
            TextButton(onClick = { onSave(emptyList()) }) { Text("clear", color = CoderDim) }
        },
    )
}

// --------------------------------------------------------------- direction

/**
 * The focused project's direction, short enough to sit above the project list:
 * two lines of it, and the two ways to change it.
 */
@Composable
internal fun DirectionCard(
    state: CoderController.UiState,
    onEdit: (String) -> Unit,
    onImport: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val project = state.projects.firstOrNull { it.slug == state.focused }
    PanelCard(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("direction")
            Spacer(Modifier.width(10.dp))
            if (project == null) {
                Text(
                    "create or pick a project — its direction lives with it",
                    color = CoderDim,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Text(
                    if (project.direction.isBlank()) "none yet — the agent gets the idea only" else Direction.summary(project.direction, 1),
                    color = if (project.direction.isBlank()) CoderDim else CoderText.copy(alpha = 0.9f),
                    fontSize = 10.sp,
                    fontFamily = if (project.direction.isBlank()) null else Mono,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = { onEdit(project.slug) },
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                ) { Text(if (project.direction.isBlank()) "write" else "edit", color = CoderDim, fontSize = 10.sp, fontFamily = Mono) }
                TextButton(
                    onClick = { onImport(project.slug) },
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                ) { Text("import", color = CoderDim, fontSize = 10.sp, fontFamily = Mono) }
            }
        }
    }
}

/** The direction, editable: markdown saved with the project and sent to pi as its system prompt's appendix. */
@Composable
internal fun DirectionSheet(
    controller: CoderController,
    state: CoderController.UiState,
    slug: String,
    onImport: () -> Unit,
    onDismiss: () -> Unit,
) {
    val project = state.projects.firstOrNull { it.slug == slug } ?: return
    var text by remember(project.direction) { mutableStateOf(project.direction) }
    val path = state.workspacePath?.let { "$it/staging/$slug/${Direction.PATH}" } ?: Direction.PATH
    val dirty = text != project.direction
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = CoderPanel, sheetState = sheetState) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.94f).padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionLabel("direction")
                Spacer(Modifier.width(8.dp))
                MonoLine(project.slug, size = 10, color = CoderPurple)
                Spacer(Modifier.weight(1f))
                IconButtonCompact("Close", Icons.Default.Close, onDismiss)
            }
            Text(
                "Markdown. Appended to the agent's system prompt with --append-system-prompt, so it shapes every prompt in the session. Changing it restarts a live session.",
                color = CoderDim,
                fontSize = 10.sp,
                lineHeight = 14.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
            MonoLine(path, size = 9, maxLines = 2, modifier = Modifier.padding(top = 4.dp))
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                placeholder = { Text("what this app is for, and what it must never become…", color = CoderDim, fontSize = 12.sp) },
                textStyle = TextStyle(color = CoderText, fontSize = 12.sp, fontFamily = Mono, lineHeight = 17.sp),
                modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp).weight(1f),
            )
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                PillButton(
                    text = "save direction",
                    selected = true,
                    onClick = { controller.setDirection(slug, text); onDismiss() },
                    enabled = dirty,
                )
                Spacer(Modifier.width(10.dp))
                TextButton(onClick = onImport) {
                    Text("import a note…", color = CoderDim, fontSize = 11.sp, fontFamily = Mono)
                }
                Spacer(Modifier.weight(1f))
                MonoLine("never overwrites", size = 9)
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}
