package com.serverbox.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.NoteAdd
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val TEXT_EXTENSIONS = setOf(
    "txt", "properties", "json", "yml", "yaml", "toml", "cfg", "conf", "config",
    "log", "sh", "xml", "ini", "md", "mcmeta", "lst", "env", "csv", "html", "js", "css",
)

/** Files above this size open in the read-only, virtualized viewer instead of the editor. */
private const val MAX_EDITABLE_BYTES = 200_000L

private fun isTextFile(name: String): Boolean {
    val ext = name.substringAfterLast('.', "").lowercase()
    return ext in TEXT_EXTENSIONS
}

/**
 * File manager for a server directory: browse, edit text files (server.properties, configs…),
 * create, rename and delete — the same role the folder button plays in Anvil-MC.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileManagerScreen(
    vm: AppViewModel,
    serverId: String,
    onBack: () -> Unit,
) {
    val servers by vm.servers.collectAsStateWithLifecycle()
    val config = servers.firstOrNull { it.id == serverId }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var path by rememberSaveable { mutableStateOf("") }
    var entries by remember { mutableStateOf<List<AppViewModel.FileEntry>>(emptyList()) }
    var revision by remember { mutableStateOf(0) }

    var editing by remember { mutableStateOf<AppViewModel.FileEntry?>(null) }
    var editorText by remember { mutableStateOf("") }
    var viewing by remember { mutableStateOf<AppViewModel.FileEntry?>(null) }
    var viewLines by remember { mutableStateOf<List<String>>(emptyList()) }
    var renaming by remember { mutableStateOf<AppViewModel.FileEntry?>(null) }
    var creatingDir by remember { mutableStateOf(false) }
    var showCreate by remember { mutableStateOf(false) }
    var nameInput by remember { mutableStateOf("") }

    LaunchedEffect(serverId, path, revision) {
        entries = withContext(Dispatchers.IO) { vm.listDir(serverId, path) }
    }

    // Hardware/gesture back goes up one folder before leaving the manager.
    BackHandler {
        if (path.isNotBlank()) path = path.substringBeforeLast('/', "") else onBack()
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        config?.name ?: "Archivos",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Volver")
                    }
                },
                actions = {
                    IconButton(onClick = {
                        nameInput = ""
                        creatingDir = false
                        showCreate = true
                    }) {
                        Icon(Icons.Default.NoteAdd, contentDescription = "Nuevo archivo")
                    }
                    IconButton(onClick = {
                        nameInput = ""
                        creatingDir = true
                        showCreate = true
                    }) {
                        Icon(Icons.Default.CreateNewFolder, contentDescription = "Nueva carpeta")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize(),
        ) {
            Breadcrumb(path = path, onNavigate = { path = it })

            if (entries.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        "Esta carpeta está vacía.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        start = 12.dp,
                        end = 12.dp,
                        bottom = 24.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(entries, key = { it.relativePath }) { entry ->
                        FileRow(
                            entry = entry,
                            onOpen = {
                                if (entry.isDirectory) {
                                    path = entry.relativePath
                                } else if (isTextFile(entry.name)) {
                                    scope.launch {
                                        if (entry.size > MAX_EDITABLE_BYTES) {
                                            viewLines = withContext(Dispatchers.IO) {
                                                vm.readLines(serverId, entry.relativePath)
                                            }
                                            viewing = entry
                                        } else {
                                            val text = withContext(Dispatchers.IO) {
                                                vm.readTextFile(serverId, entry.relativePath)
                                            }
                                            editorText = text
                                            editing = entry
                                        }
                                    }
                                } else {
                                    android.widget.Toast.makeText(
                                        context,
                                        "Vista previa no disponible para este tipo de archivo",
                                        android.widget.Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            },
                            onRename = {
                                nameInput = entry.name
                                renaming = entry
                            },
                            onDelete = {
                                scope.launch {
                                    withContext(Dispatchers.IO) { vm.deleteEntry(serverId, entry.relativePath) }
                                    revision++
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    val target = editing
    if (target != null) {
        FileEditorDialog(
            name = target.name,
            value = editorText,
            onValueChange = { editorText = it },
            onDismiss = { editing = null },
            onSave = {
                scope.launch {
                    withContext(Dispatchers.IO) { vm.writeTextFile(serverId, target.relativePath, editorText) }
                    editing = null
                    revision++
                    android.widget.Toast.makeText(context, "Guardado", android.widget.Toast.LENGTH_SHORT).show()
                }
            },
        )
    }

    val viewingFile = viewing
    if (viewingFile != null) {
        ReadOnlyFileDialog(
            name = viewingFile.name,
            lines = viewLines,
            onDismiss = { viewing = null },
        )
    }

    if (showCreate) {
        TextPromptDialog(
            title = if (creatingDir) "Nueva carpeta" else "Nuevo archivo",
            value = nameInput,
            onValueChange = { nameInput = it },
            onDismiss = { showCreate = false },
            onConfirm = {
                val name = nameInput
                scope.launch {
                    withContext(Dispatchers.IO) { vm.createEntry(serverId, path, name, creatingDir) }
                    showCreate = false
                    revision++
                }
            },
        )
    }

    val rename = renaming
    if (rename != null) {
        TextPromptDialog(
            title = "Renombrar",
            value = nameInput,
            onValueChange = { nameInput = it },
            onDismiss = { renaming = null },
            onConfirm = {
                val name = nameInput
                scope.launch {
                    withContext(Dispatchers.IO) { vm.renameEntry(serverId, rename.relativePath, name) }
                    renaming = null
                    revision++
                }
            },
        )
    }
}

@Composable
private fun Breadcrumb(path: String, onNavigate: (String) -> Unit) {
    val parts = if (path.isBlank()) emptyList() else path.split('/')
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "Home",
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.SemiBold,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.clickable { onNavigate("") },
        )
        parts.forEachIndexed { index, part ->
            Text(
                "  /  ",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
            val target = parts.take(index + 1).joinToString("/")
            Text(
                part,
                color = if (index == parts.lastIndex) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.primary,
                fontWeight = if (index == parts.lastIndex) FontWeight.Bold else FontWeight.SemiBold,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                modifier = Modifier.clickable { onNavigate(target) },
            )
        }
    }
}

@Composable
private fun FileRow(
    entry: AppViewModel.FileEntry,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Surface(
        onClick = onOpen,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (entry.isDirectory) Icons.Default.Folder else Icons.Default.Description,
                    contentDescription = null,
                    tint = if (entry.isDirectory) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    entry.name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = buildString {
                        if (entry.isDirectory) append("Carpeta") else append(formatSize(entry.size))
                        append(" · ")
                        append(formatDate(entry.modified))
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Box {
                IconButton(onClick = { menu = true }) {
                    Icon(
                        Icons.Default.MoreVert,
                        contentDescription = "Opciones",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text("Renombrar") },
                        leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                        onClick = {
                            menu = false
                            onRename()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Eliminar", color = MaterialTheme.colorScheme.error) },
                        leadingIcon = {
                            Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                        },
                        onClick = {
                            menu = false
                            onDelete()
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FileEditorDialog(
    name: String,
    value: String,
    onValueChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .imePadding()
                    .padding(12.dp),
            ) {
                Text(
                    name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = value,
                    onValueChange = onValueChange,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    textStyle = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                    ),
                    shape = RoundedCornerShape(12.dp),
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                        Text("Cancelar")
                    }
                    Button(
                        onClick = onSave,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                    ) {
                        Text("Guardar", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun ReadOnlyFileDialog(
    name: String,
    lines: List<String>,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "Solo lectura · ${lines.size} líneas",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = onDismiss) { Text("Cerrar") }
                }
                Spacer(Modifier.height(8.dp))
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    shape = RoundedCornerShape(12.dp),
                    color = androidx.compose.ui.graphics.Color(0xFF0D0F0D),
                    border = androidx.compose.foundation.BorderStroke(1.dp, androidx.compose.ui.graphics.Color(0xFF2E332E)),
                ) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        itemsIndexed(lines) { _, line ->
                            Text(
                                text = line,
                                color = androidx.compose.ui.graphics.Color(0xFFD5DBD3),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TextPromptDialog(
    title: String,
    value: String,
    onValueChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = value.isNotBlank()) { Text("Aceptar") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancelar") }
        },
    )
}

private fun formatSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1024.0 * 1024 * 1024))
    bytes >= 1L shl 20 -> "%.1f MB".format(bytes / (1024.0 * 1024))
    bytes >= 1L shl 10 -> "%.0f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}

private fun formatDate(millis: Long): String =
    if (millis <= 0) "—" else SimpleDateFormat("dd/MM/yy HH:mm", Locale.getDefault()).format(Date(millis))
