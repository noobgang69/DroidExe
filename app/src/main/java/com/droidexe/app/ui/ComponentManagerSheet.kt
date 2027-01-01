package com.droidexe.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.droidexe.app.model.InstalledComponent
import com.droidexe.app.model.UpstreamRelease

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ComponentManagerSheet(
    installed: List<InstalledComponent>,
    releases: List<UpstreamRelease>,
    busyProgress: Pair<String, Float>?,
    onDismiss: () -> Unit,
    onFetchUpdates: () -> Unit,
    onInstallRelease: (UpstreamRelease) -> Unit,
    onImportLocal: () -> Unit,
    onSetActive: (String) -> Unit,
    onDelete: (String) -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surfaceVariant) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Component Manager", style = MaterialTheme.typography.headlineSmall)
                Row {
                    FilledTonalButton(
                        onClick = onImportLocal,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("import_local_component_button")
                    ) {
                        Icon(Icons.Rounded.FileUpload, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text("IMPORT")
                    }
                    Spacer(Modifier.width(6.dp))
                    IconButton(onClick = onFetchUpdates, modifier = Modifier.testTag("fetch_github_updates_button")) {
                        Icon(Icons.Rounded.CloudSync, contentDescription = "Fetch GitHub releases")
                    }
                }
            }

            busyProgress?.let { (label, progress) ->
                Column {
                    Text(label, style = MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                }
            }

            LazyColumn(
                modifier = Modifier.heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (releases.isNotEmpty()) {
                    item { Text("Upstream GitHub Releases", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary) }
                    items(releases, key = { "${it.repo}_${it.tagName}" }) { rel ->
                        ListItem(
                            headlineContent = { Text("${rel.repo.substringAfter('/')} ${rel.tagName}") },
                            supportingContent = { Text(rel.assetName) },
                            trailingContent = {
                                TextButton(onClick = { onInstallRelease(rel) }) { Text("INSTALL") }
                            }
                        )
                    }
                }
                item { Text("Installed Drivers & Runtimes (${installed.size})", style = MaterialTheme.typography.titleSmall) }
                items(installed, key = { it.id }) { item ->
                    ListItem(
                        headlineContent = { Text(item.name) },
                        supportingContent = { Text("${item.category.name} · ${item.source} · ${item.version}") },
                        leadingContent = {
                            RadioButton(selected = item.isActive, onClick = { onSetActive(item.id) })
                        },
                        trailingContent = {
                            IconButton(onClick = { onDelete(item.id) }) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete ${item.name}")
                            }
                        }
                    )
                }
            }
        }
    }
}
