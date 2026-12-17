/*
 * Copyright (C) 2026 Kamil Lulko <kamil.lulko@gmail.com>
 * Licensed under GPL v3 — see app/src/main/cpp/plugin/IPlugin.h for full notice.
 */

package com.varcain.guitarrackcraft.ui.vst

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.varcain.guitarrackcraft.engine.GpuDetector
import com.varcain.guitarrackcraft.engine.NativeEngine
import com.varcain.guitarrackcraft.engine.RackManager
import com.varcain.guitarrackcraft.engine.Renderer
import com.varcain.guitarrackcraft.engine.RendererPreferenceManager
import com.varcain.guitarrackcraft.engine.WineEnvFile
import androidx.lifecycle.viewmodel.compose.viewModel
import com.varcain.vsthost.NativeBridge
import com.varcain.vsthost.PeFlag
import com.varcain.vsthost.util.deleteTreeNoFollow
import com.varcain.vsthost.wine.WineSetup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** One imported VST as persisted in filesDir/vst_plugins/registry.json. */
data class VstRegistryEntry(
    val uuid: String,
    val displayName: String,
    val format: String,   // "VST2" or "VST3"
    val dllPath: String,
    val is64Bit: Boolean,
    /** Absolute path of the shared "activation environment" wineprefix this
     *  plugin runs in (a manager's wineprefix_e<uuid> it was installed into).
     *  null => legacy per-plugin prefix wineprefix_v<uuid> (the engine derives
     *  it from uuid). Only emitted to JSON when non-null so legacy registries
     *  round-trip byte-identical. */
    val prefixPath: String? = null,
)

/** One installed activator/"manager" .exe (IK Multimedia Product Manager,
 *  iLok License Manager, Native Access, …) as persisted in
 *  filesDir/vst_plugins/executables.json. Re-launching it from VstManagerScreen
 *  runs against [prefixPath] so it remembers login state, downloaded products,
 *  and (crucially) keeps activations live + re-validatable.
 *
 *  An "activation environment" is a [prefixPath] that may host SEVERAL
 *  activators (sharing one [environmentId]) plus the plugins they license
 *  (VstRegistryEntry rows whose prefixPath == this prefixPath). [environmentId]
 *  is null for legacy single-activator rows → each is its own environment,
 *  keyed by prefixPath. */
data class VstExecutableEntry(
    val uuid: String,
    val displayName: String,
    val exePath: String,           // absolute path of the .exe inside its wineprefix
    val prefixPath: String,        // absolute path of the wineprefix itself
    val environmentId: String? = null,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VstManagerScreen(onNavigateBack: () -> Unit, initialAction: String? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf(VstRegistry.read(context)) }
    var executables by remember { mutableStateOf(VstExecutableRegistry.read(context)) }
    var importingName by remember { mutableStateOf<String?>(null) }

    var blockingOperation by remember { mutableStateOf<String?>(null) }

    // Set once initialAction's picker was opened. Declared above the installer
    // early return so it stays composed (and saved) while the installer runs.
    var initialActionDone by rememberSaveable { mutableStateOf(false) }

    // Plugin-editor renderer selector. Turnip (GPU) is only offered on Adreno
    // devices; everywhere else only software lavapipe can run.
    val isAdreno = remember { GpuDetector.isAdreno() }
    val rendererOptions = remember(isAdreno) {
        if (isAdreno) listOf(Renderer.TURNIP, Renderer.LAVAPIPE) else listOf(Renderer.LAVAPIPE)
    }
    var selectedRenderer by remember { mutableStateOf(RendererPreferenceManager.getRenderer(context)) }

    // Installer flow: full-screen overlay while installerVm.state != IDLE.
    val installerVm: VstInstallerViewModel = viewModel()
    val installerState by installerVm.state.collectAsState()
    val installerError by installerVm.errorMessage.collectAsState()
    LaunchedEffect(installerError) {
        installerError?.let {
            Toast.makeText(context, it, Toast.LENGTH_LONG).show()
            installerVm.consumeError()
            // Re-read in case the installer's PICK phase wrote new entries.
            entries = VstRegistry.read(context)
        }
    }
    LaunchedEffect(installerState) {
        // PICK→IDLE transition writes the picked plugins; refresh both lists
        // (PICK can register VSTs, executables, or both).
        if (installerState == VstInstallerViewModel.State.IDLE) {
            entries = VstRegistry.read(context)
            executables = VstExecutableRegistry.read(context)
        }
    }
    if (installerState != VstInstallerViewModel.State.IDLE) {
        VstInstallerScreen(installerVm)
        return
    }

    val exePickerLauncher = rememberLauncherForActivityResult(
        // Multi-select so users can pick an installer .exe TOGETHER with its
        // companion .bin files (e.g. Inno Setup multi-part installers like
        // TONEX). SAF won't let us walk to siblings from a single URI, so the
        // user has to select them all in one picker pass.
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            blockingOperation = "Preparing installer"
            val staged = try {
                withContext(Dispatchers.IO) {
                    if (!VstHostSetup.ensureWineRoot(context)) return@withContext null
                    stageInstaller(context, uris)
                }
            } finally {
                blockingOperation = null
            }
            if (staged == null) {
                Toast.makeText(context, "Couldn't stage the installer file", Toast.LENGTH_LONG).show()
                return@launch
            }
            installerVm.installFromExe(staged.absolutePath, staged.nameWithoutExtension)
        }
    }

    // "Install into this environment…" — run a picked installer INSIDE an
    // existing manager's prefix so the plugin lands where the manager's licence
    // lives (the activation catches). pendingEnv carries which environment the
    // per-row button targeted into the picker callback.
    var pendingEnv by remember { mutableStateOf<VstExecutableEntry?>(null) }
    val envExePickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        val env = pendingEnv
        pendingEnv = null
        if (uris.isEmpty() || env == null) return@rememberLauncherForActivityResult
        scope.launch {
            blockingOperation = "Preparing installer"
            val staged = try {
                withContext(Dispatchers.IO) {
                    if (!VstHostSetup.ensureWineRoot(context)) return@withContext null
                    stageInstaller(context, uris)
                }
            } finally {
                blockingOperation = null
            }
            if (staged == null) {
                Toast.makeText(context, "Couldn't stage the installer file", Toast.LENGTH_LONG).show()
                return@launch
            }
            installerVm.installIntoEnvironment(
                staged.absolutePath, staged.nameWithoutExtension, env)
        }
    }

    val pickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            blockingOperation = "Importing plugin"
            val result = try {
                withContext(Dispatchers.IO) {
                    // First-import path: extract wine binaries if not done. Slow
                    // (~5-10s) the first time, instant on subsequent imports.
                    if (!VstHostSetup.ensureWineRoot(context)) {
                        return@withContext ImportResult.Err("Wine runtime setup failed (see logcat)")
                    }
                    val r = VstRegistry.importFrom(context, uri)
                    if (r is ImportResult.Ok) {
                        // Per-plugin prefix needs to exist BEFORE the audio engine
                        // tries to spawn wine. Also prime WineHostProcess' one-time
                        // service bootstrap so first rack add doesn't pay it.
                        if (VstHostSetup.ensurePluginPrefix(context, r.uuid)) {
                            VstHostSetup.bootstrapPluginPrefixServices(context, r.uuid)
                        }
                    }
                    r
                }
            } finally {
                blockingOperation = null
            }
            when (result) {
                is ImportResult.Ok -> {
                    entries = VstRegistry.read(context)
                    importingName = result.displayName
                    // Trigger native PluginRegistry refresh so the new VST
                    // appears in the browser without restarting the engine.
                    runCatching { NativeEngine.getInstance().nativeRefreshPluginRegistry() }
                    Toast.makeText(
                        context,
                        "Imported ${result.displayName} — available in Add Plugin",
                        Toast.LENGTH_LONG
                    ).show()
                }
                is ImportResult.Err ->
                    Toast.makeText(context, result.reason, Toast.LENGTH_LONG).show()
            }
        }
    }

    // Shortcut from the plugin browser: open the matching picker once. A
    // cancelled picker just leaves the user here.
    LaunchedEffect(Unit) {
        if (initialActionDone) return@LaunchedEffect
        initialActionDone = true
        when (initialAction) {
            VST_ACTION_IMPORT -> pickerLauncher.launch(arrayOf("*/*"))
            VST_ACTION_INSTALL -> exePickerLauncher.launch(arrayOf("*/*"))
        }
    }

    BackHandler(enabled = blockingOperation != null) { }

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("Manage VST") },
                    navigationIcon = {
                        IconButton(onClick = onNavigateBack) {
                            Icon(Icons.Default.ArrowBack, contentDescription = "Back")
                        }
                    }
                )
            }
        ) { padding ->
            Column(
                modifier = Modifier.padding(padding).fillMaxSize().padding(16.dp)
            ) {
                LazyColumn(modifier = Modifier.weight(1f)) {
                    item {
                        Text(
                            "Plugin editor renderer",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(Modifier.height(8.dp))
                        RendererDropdown(
                            options = rendererOptions,
                            selected = selectedRenderer,
                            onSelected = { r ->
                                selectedRenderer = r
                                RendererPreferenceManager.setRenderer(context, r)
                                scope.launch(Dispatchers.IO) { WineEnvFile.applyRenderer(context, r) }
                            }
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            if (isAdreno)
                                "Applies to plugin editors opened after this change. Remove and re-add a plugin (or restart the app) to switch a running one."
                            else
                                "This device has no Adreno GPU — only software rendering is available.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(20.dp))
                    }
                    item {
                        Text(
                            "Imported VSTs",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    if (entries.isEmpty()) {
                        item {
                            Text(
                                "No VSTs imported yet. Tap Import below to pick a .dll or .vst3 file.",
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    } else {
                        items(entries, key = { "vst-${it.uuid}" }) { e ->
                            VstRow(
                                entry = e,
                                environmentLabel = e.prefixPath?.let { p ->
                                    executables.firstOrNull { it.prefixPath == p }?.displayName
                                        ?: "shared"
                                },
                                onOpenEditor = {
                                    openVstEditor(context, e.uuid)
                                },
                                onRemove = {
                                    scope.launch(Dispatchers.IO) {
                                        VstRegistry.remove(context, e.uuid)
                                        val updated = VstRegistry.read(context)
                                        withContext(Dispatchers.Main) {
                                            entries = updated
                                            runCatching {
                                                NativeEngine.getInstance().nativeRefreshPluginRegistry()
                                            }
                                        }
                                    }
                                }
                            )
                            Divider()
                        }
                    }
                    item {
                        Spacer(Modifier.height(16.dp))
                        Text(
                            "Activation environments",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Plugin managers (IK Multimedia, Native Access, etc.). Each hosts its " +
                            "plugins in one prefix so licences stay live. ▶ opens/re-validates; " +
                            "+ installs an external installer (.exe) straight into the environment " +
                            "so its activation catches; closing it scans the prefix for new plugins.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    if (executables.isEmpty()) {
                        item {
                            Text(
                                "No managers registered. Use \"Install from .exe…\" below; " +
                                "any manager-style .exe found in the install will appear here.",
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    } else {
                        items(executables, key = { "exe-${it.uuid}" }) { e ->
                            ExecutableRow(
                                entry = e,
                                pluginCount = entries.count { it.prefixPath == e.prefixPath },
                                onInstallInto = {
                                    pendingEnv = e
                                    envExePickerLauncher.launch(arrayOf("*/*"))
                                },
                                onLaunch = {
                                    installerVm.launchExecutable(e)
                                },
                                onRemove = {
                                    scope.launch(Dispatchers.IO) {
                                        // Returns >0 when the environment prefix still hosts
                                        // plugins (or sibling activators) and was therefore
                                        // NOT deleted — the row is gone but the prefix is kept.
                                        val stillReferenced =
                                            VstExecutableRegistry.remove(context, e.uuid)
                                        val updated = VstExecutableRegistry.read(context)
                                        withContext(Dispatchers.Main) {
                                            executables = updated
                                            if (stillReferenced > 0) {
                                                Toast.makeText(
                                                    context,
                                                    "Removed the manager, but kept its prefix — " +
                                                        "$stillReferenced plugin(s) still use it. " +
                                                        "Remove those plugins first to reclaim the space.",
                                                    Toast.LENGTH_LONG
                                                ).show()
                                            }
                                        }
                                    }
                                }
                            )
                            Divider()
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                Button(
                    onClick = { pickerLauncher.launch(arrayOf("*/*")) },
                    enabled = blockingOperation == null,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Import VST…")
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { exePickerLauncher.launch(arrayOf("*/*")) },
                    enabled = blockingOperation == null,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Install from .exe…")
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "For multi-part installers (Inno Setup, NSIS with .bin payloads), " +
                    "select the .exe AND its companion .bin files together.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        // First launch after an app update may still be unpacking the Windows
        // runtime (ensureWineRoot waits for it) — say so instead of a bare label.
        val runtimeProgress by WineSetup.progress.collectAsState()
        blockingOperation?.let { label ->
            val p = runtimeProgress
            VstBlockingOperationOverlay(
                label = if (p is WineSetup.RuntimeProgress.Extracting) {
                    "Unpacking Windows runtime… ${p.done} / ${p.total}"
                } else label
            )
        }
    }
}

@Composable
private fun VstBlockingOperationOverlay(label: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .zIndex(100f)
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f))
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        event.changes.forEach { it.consume() }
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Surface(
            tonalElevation = 8.dp,
            shadowElevation = 8.dp,
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 28.dp, vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                CircularProgressIndicator(strokeWidth = 3.dp)
                Text(
                    text = "$label...",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RendererDropdown(
    options: List<Renderer>,
    selected: Renderer,
    onSelected: (Renderer) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = it }
    ) {
        OutlinedTextField(
            value = selected.label,
            onValueChange = {},
            readOnly = true,
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(),
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) }
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            options.forEach { renderer ->
                DropdownMenuItem(
                    text = { Text(renderer.label) },
                    onClick = {
                        onSelected(renderer)
                        expanded = false
                    }
                )
            }
        }
    }
}

@Composable
private fun VstRow(
    entry: VstRegistryEntry,
    /** Display name of the activation environment this plugin lives in (its
     *  manager), or null for a standalone (legacy) plugin in its own prefix. */
    environmentLabel: String?,
    onOpenEditor: () -> Unit,
    onRemove: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(entry.displayName, style = MaterialTheme.typography.bodyLarge,
                 maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${entry.format} · ${if (entry.is64Bit) "x64" else "x86"}",
                 style = MaterialTheme.typography.bodySmall)
            if (environmentLabel != null) {
                Text("in $environmentLabel environment",
                     style = MaterialTheme.typography.labelSmall,
                     color = MaterialTheme.colorScheme.primary,
                     maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        IconButton(onClick = onOpenEditor) {
            Icon(Icons.Default.OpenInNew, contentDescription = "Open ${entry.displayName} editor")
        }
        IconButton(onClick = onRemove) {
            Icon(Icons.Default.Delete, contentDescription = "Remove ${entry.displayName}")
        }
    }
}

@Composable
private fun ExecutableRow(
    entry: VstExecutableEntry,
    /** Number of plugins running in this activator's environment prefix. */
    pluginCount: Int,
    onInstallInto: () -> Unit,
    onLaunch: () -> Unit,
    onRemove: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(entry.displayName, style = MaterialTheme.typography.bodyLarge,
                 maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                if (pluginCount > 0)
                    "Activation environment · $pluginCount plugin${if (pluginCount == 1) "" else "s"}"
                else "Activation environment",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = onInstallInto) {
            Icon(Icons.Default.Add,
                 contentDescription = "Install a plugin into ${entry.displayName}'s environment")
        }
        IconButton(onClick = onLaunch) {
            Icon(Icons.Default.PlayArrow,
                 contentDescription = "Open / re-validate ${entry.displayName}")
        }
        IconButton(onClick = onRemove) {
            Icon(Icons.Default.Delete, contentDescription = "Remove ${entry.displayName}")
        }
    }
}

/** Copy the picked installer URIs into a single staging directory under
 *  filesDir/installers/<uuid>/ that wine can read.
 *
 *  Accepts multiple URIs because multi-part Inno Setup installers (e.g.
 *  TONEX) ship as `<basename>.exe` + `<basename>-1.bin` + `<basename>-2.bin`
 *  and the .exe will fail to start (with a misleading "wrong Windows
 *  version" error) if the .bin files aren't found next to it. Filenames
 *  are PRESERVED so Inno's basename-matching logic finds the bins.
 *
 *  Returns the staged .exe File (the first .exe among the picks, or the
 *  first URI if none has an .exe extension). */
private fun stageInstaller(context: Context, uris: List<Uri>): File? {
    if (uris.isEmpty()) return null
    val cr = context.contentResolver
    val dir = File(context.filesDir, "installers/${UUID.randomUUID().toString().take(8)}")
        .apply { mkdirs() }

    fun displayNameOf(u: Uri): String =
        cr.query(u, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (c.moveToFirst() && idx >= 0) c.getString(idx) else null
        } ?: "file.bin"

    var exeFile: File? = null
    for (u in uris) {
        val name = displayNameOf(u).replace('/', '_').replace('\\', '_')
        val target = File(dir, name)
        runCatching {
            cr.openInputStream(u)?.use { input ->
                target.outputStream().use { input.copyTo(it) }
            }
        }.getOrNull() ?: continue
        if (exeFile == null && name.endsWith(".exe", ignoreCase = true)) {
            exeFile = target
        }
    }
    // Fallback: if no .exe was picked, use the first staged file (lets us
    // surface a clear error from the installer flow rather than a NPE here).
    return exeFile ?: dir.listFiles()?.firstOrNull()
}

/** Find the rack position of the VST with [uuid] (if added) and launch
 *  VstEditorActivity bound to its wine display. Otherwise toast a hint. */
private fun openVstEditor(context: Context, uuid: String) {
    val rackPlugins = runCatching { RackManager.getRackPlugins() }.getOrNull().orEmpty()
    val expectedId = "VST2:$uuid"
    val position = rackPlugins.indexOfFirst { it.id == expectedId || it.id.endsWith(":$uuid") }
    if (position < 0) {
        Toast.makeText(
            context,
            "Add this plugin to the rack first, then open its editor.",
            Toast.LENGTH_LONG,
        ).show()
        return
    }
    val display = NativeEngine.getInstance().nativeGetRackPluginX11Display(position)
    if (display < 0) {
        Toast.makeText(
            context,
            "Plugin is in the rack but hasn't allocated a display yet — try again.",
            Toast.LENGTH_LONG,
        ).show()
        return
    }
    context.startActivity(VstEditorActivity.intent(context, display, position))
}

/** Filesystem + JSON I/O for the VST registry. Schema matches what
 *  vsthost_lib's C++ VstFactory::loadRegistry() expects. */
object VstRegistry {
    private const val DIR_NAME = "vst_plugins"
    private const val REGISTRY_FILE = "registry.json"

    fun registryFile(context: Context): File =
        File(context.filesDir, "$DIR_NAME/$REGISTRY_FILE")

    fun pluginsDir(context: Context): File =
        File(context.filesDir, DIR_NAME).apply { mkdirs() }

    fun read(context: Context): List<VstRegistryEntry> {
        val f = registryFile(context)
        if (!f.exists()) return emptyList()
        val body = f.readText()
        val arrStart = body.indexOf("\"plugins\"").takeIf { it >= 0 } ?: return emptyList()
        val arrOpen = body.indexOf('[', arrStart).takeIf { it >= 0 } ?: return emptyList()
        val entries = mutableListOf<VstRegistryEntry>()
        var i = arrOpen + 1
        while (i < body.length) {
            val obj = body.indexOf('{', i).takeIf { it >= 0 } ?: break
            val objEnd = body.indexOf('}', obj).takeIf { it >= 0 } ?: break
            val o = body.substring(obj, objEnd + 1)
            val uuid = extractString(o, "uuid")
            val name = extractString(o, "displayName")
            val fmt  = extractString(o, "format").ifEmpty { "VST2" }
            val dll  = extractString(o, "dllPath")
            val x64  = extractBool(o, "is64Bit", true)
            val prefix = extractString(o, "prefixPath").ifEmpty { null }
            if (uuid.isNotEmpty() && dll.isNotEmpty()) {
                entries.add(VstRegistryEntry(uuid, name, fmt, dll, x64, prefix))
            }
            i = objEnd + 1
        }
        return entries
    }

    fun write(context: Context, entries: List<VstRegistryEntry>) {
        val f = registryFile(context).also { it.parentFile?.mkdirs() }
        val sb = StringBuilder("{\n  \"plugins\": [\n")
        entries.forEachIndexed { idx, e ->
            sb.append("    {")
            sb.append("\"uuid\":\"${esc(e.uuid)}\",")
            sb.append("\"displayName\":\"${esc(e.displayName)}\",")
            sb.append("\"format\":\"${esc(e.format)}\",")
            sb.append("\"dllPath\":\"${esc(e.dllPath)}\",")
            // Emit prefixPath only when set so legacy registries round-trip byte-identical.
            if (e.prefixPath != null) sb.append("\"prefixPath\":\"${esc(e.prefixPath)}\",")
            sb.append("\"is64Bit\":${e.is64Bit}")
            sb.append("}")
            if (idx < entries.lastIndex) sb.append(",")
            sb.append("\n")
        }
        sb.append("  ]\n}\n")
        f.writeText(sb.toString())
    }

    fun importFrom(context: Context, uri: Uri): ImportResult {
        val cr = context.contentResolver
        val displayName = cr.query(uri, null, null, null, null)?.use { c ->
            val nameIdx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (c.moveToFirst() && nameIdx >= 0) c.getString(nameIdx) else "plugin.dll"
        } ?: "plugin.dll"

        val uuid = UUID.randomUUID().toString()
        val pluginDir = File(pluginsDir(context), uuid).apply { mkdirs() }
        // Inspect first to learn VST2 vs VST3, then save with the right extension.
        // The launcher (WineHostProcess.cpp) auto-switches between vst_host.exe
        // and vst3_host.exe based on whether the first plugin path ends in
        // ".vst3" — so the extension is load-bearing, not cosmetic.
        val tmpFile = File(pluginDir, "plugin.tmp")
        cr.openInputStream(uri)?.use { input ->
            tmpFile.outputStream().use { input.copyTo(it) }
        } ?: return ImportResult.Err("Could not open picked file")

        val flags = NativeBridge.nativeInspectPluginExports(tmpFile.absolutePath)
        val isValidPe = (flags and PeFlag.VALID) != 0 && (flags and PeFlag.IS_DLL) != 0
        val isVst2    = (flags and PeFlag.HAS_VSTPLUGINMAIN) != 0
        val isVst3    = (flags and PeFlag.HAS_VST3_FACTORY) != 0
        val is64Bit   = (flags and PeFlag.IS_64) != 0

        if (!isValidPe) {
            tmpFile.delete(); pluginDir.delete()
            return ImportResult.Err("Not a valid Windows PE file")
        }
        if (!isVst2 && !isVst3) {
            tmpFile.delete(); pluginDir.delete()
            return ImportResult.Err("File is a DLL but exports no VST entry point")
        }

        // VST3 plugins are stored with .vst3 extension so vst3_host.exe gets
        // selected by the launcher. VST2 keeps .dll.
        val targetFile = File(pluginDir, if (isVst3) "plugin.vst3" else "plugin.dll")
        tmpFile.renameTo(targetFile)

        val stem = displayName.removeSuffix(".dll").removeSuffix(".vst3")
        val entry = VstRegistryEntry(
            uuid = uuid,
            displayName = stem,
            format = if (isVst3) "VST3" else "VST2",
            dllPath = targetFile.absolutePath,
            is64Bit = is64Bit,
        )
        val all = read(context).toMutableList().also { it.add(entry) }
        write(context, all)
        return ImportResult.Ok(uuid, stem)
    }

    fun remove(context: Context, uuid: String) {
        val all = read(context).filter { it.uuid != uuid }
        write(context, all)
        File(pluginsDir(context), uuid).deleteTreeNoFollow()
    }

    private fun esc(s: String): String =
        s.replace("\\", "\\\\").replace("\"", "\\\"")

    private fun extractString(s: String, key: String): String {
        val needle = "\"$key\""
        var p = s.indexOf(needle); if (p < 0) return ""
        p = s.indexOf(':', p);     if (p < 0) return ""
        p = s.indexOf('"', p);     if (p < 0) return ""
        ++p
        val sb = StringBuilder()
        while (p < s.length && s[p] != '"') {
            if (s[p] == '\\' && p + 1 < s.length) { sb.append(s[p + 1]); p += 2 }
            else                                   { sb.append(s[p]);     ++p    }
        }
        return sb.toString()
    }

    private fun extractBool(s: String, key: String, def: Boolean): Boolean {
        val needle = "\"$key\""
        var p = s.indexOf(needle); if (p < 0) return def
        p = s.indexOf(':', p);     if (p < 0) return def
        ++p
        while (p < s.length && (s[p] == ' ' || s[p] == '\t')) ++p
        return when {
            s.startsWith("true",  p) -> true
            s.startsWith("false", p) -> false
            else                     -> def
        }
    }
}

sealed class ImportResult {
    data class Ok(val uuid: String, val displayName: String) : ImportResult()
    data class Err(val reason: String)                       : ImportResult()
}

/** Filesystem + JSON I/O for the executable (manager) registry. Sibling of
 *  [VstRegistry] but kept in a separate file so the native side's
 *  VstFactory::loadRegistry() doesn't have to parse around it. */
object VstExecutableRegistry {
    private const val DIR_NAME = "vst_plugins"
    private const val REGISTRY_FILE = "executables.json"

    fun registryFile(context: Context): File =
        File(context.filesDir, "$DIR_NAME/$REGISTRY_FILE")

    fun read(context: Context): List<VstExecutableEntry> {
        val f = registryFile(context)
        if (!f.exists()) return emptyList()
        val body = f.readText()
        val arrStart = body.indexOf("\"executables\"").takeIf { it >= 0 } ?: return emptyList()
        val arrOpen = body.indexOf('[', arrStart).takeIf { it >= 0 } ?: return emptyList()
        val entries = mutableListOf<VstExecutableEntry>()
        var i = arrOpen + 1
        while (i < body.length) {
            val obj = body.indexOf('{', i).takeIf { it >= 0 } ?: break
            val objEnd = body.indexOf('}', obj).takeIf { it >= 0 } ?: break
            val o = body.substring(obj, objEnd + 1)
            val uuid = extractString(o, "uuid")
            val name = extractString(o, "displayName")
            val exe  = extractString(o, "exePath")
            val pre  = extractString(o, "prefixPath")
            val env  = extractString(o, "environmentId").ifEmpty { null }
            if (uuid.isNotEmpty() && exe.isNotEmpty() && pre.isNotEmpty()) {
                entries.add(VstExecutableEntry(uuid, name, exe, pre, env))
            }
            i = objEnd + 1
        }
        return entries
    }

    fun write(context: Context, entries: List<VstExecutableEntry>) {
        val f = registryFile(context).also { it.parentFile?.mkdirs() }
        val sb = StringBuilder("{\n  \"executables\": [\n")
        entries.forEachIndexed { idx, e ->
            sb.append("    {")
            sb.append("\"uuid\":\"${esc(e.uuid)}\",")
            sb.append("\"displayName\":\"${esc(e.displayName)}\",")
            sb.append("\"exePath\":\"${esc(e.exePath)}\",")
            sb.append("\"prefixPath\":\"${esc(e.prefixPath)}\"")
            // Emit environmentId only when set so legacy registries round-trip byte-identical.
            if (e.environmentId != null) sb.append(",\"environmentId\":\"${esc(e.environmentId)}\"")
            sb.append("}")
            if (idx < entries.lastIndex) sb.append(",")
            sb.append("\n")
        }
        sb.append("  ]\n}\n")
        f.writeText(sb.toString())
    }

    /** Remove the activator row. Returns the number of plugins still referencing
     *  the prefix when [force] is false and the prefix is NOT deleted (caller
     *  should warn/offer cascade); returns 0 when the prefix was deleted.
     *
     *  The prefix is deleted only when nothing else references it: no OTHER
     *  activator shares the prefixPath AND no plugin's prefixPath points at it.
     *  Otherwise removing one activator would orphan an environment that still
     *  hosts plugins (or sibling activators) — the destructive bug the shared-
     *  prefix model introduces. [force]=true cascades (caller is expected to
     *  have removed the dependent plugins first). */
    fun remove(context: Context, uuid: String, force: Boolean = false): Int {
        val all = read(context)
        val target = all.firstOrNull { it.uuid == uuid } ?: return 0
        write(context, all.filter { it.uuid != uuid })

        val otherActivators = all.any { it.uuid != uuid && it.prefixPath == target.prefixPath }
        val referencingPlugins =
            VstRegistry.read(context).count { it.prefixPath == target.prefixPath }
        if (otherActivators) return referencingPlugins  // sibling activator still owns the prefix
        if (referencingPlugins > 0 && !force) return referencingPlugins  // plugins still live there

        // Safe to reclaim: no sibling activator and (no plugins OR forced cascade).
        File(target.prefixPath).deleteTreeNoFollow()
        return 0
    }

    private fun esc(s: String): String =
        s.replace("\\", "\\\\").replace("\"", "\\\"")

    private fun extractString(s: String, key: String): String {
        val needle = "\"$key\""
        var p = s.indexOf(needle); if (p < 0) return ""
        p = s.indexOf(':', p);     if (p < 0) return ""
        p = s.indexOf('"', p);     if (p < 0) return ""
        ++p
        val sb = StringBuilder()
        while (p < s.length && s[p] != '"') {
            if (s[p] == '\\' && p + 1 < s.length) { sb.append(s[p + 1]); p += 2 }
            else                                   { sb.append(s[p]);     ++p    }
        }
        return sb.toString()
    }
}
