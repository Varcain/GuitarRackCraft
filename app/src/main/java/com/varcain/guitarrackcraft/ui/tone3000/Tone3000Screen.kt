/*
 * Copyright (C) 2026 Kamil Lulko <kamil.lulko@gmail.com>
 *
 * This file is part of Guitar RackCraft.
 *
 * Guitar RackCraft is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Guitar RackCraft is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with Guitar RackCraft. If not, see <https://www.gnu.org/licenses/>.
 */

package com.varcain.guitarrackcraft.ui.tone3000

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExitToApp
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import coil.request.ImageRequest

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun Tone3000Screen(
    onNavigateBack: () -> Unit,
    onNavigateToDetail: (Tone, String?) -> Unit = { _, _ -> },
    initialTag: String? = null,
    initialGear: String? = null,
    initialPlatform: String? = null,
    sourcePluginIndex: Int = -1,
    sourceSlot: String? = null,
    viewModel: Tone3000ViewModel = viewModel()
) {
    val tones by viewModel.tones.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val error by viewModel.error.collectAsState()
    val isAuthenticated by viewModel.isAuthenticated.collectAsState()
    val user by viewModel.user.collectAsState()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    val selectedGear by viewModel.selectedGear.collectAsState()
    val selectedPlatform by viewModel.selectedPlatform.collectAsState()
    val selectedTags by viewModel.selectedTags.collectAsState()
    val selectedSizes by viewModel.selectedSizes.collectAsState()
    val selectedArchitecture by viewModel.selectedArchitecture.collectAsState()
    val calibratedOnly by viewModel.calibratedOnly.collectAsState()
    val verifiedOnly by viewModel.verifiedOnly.collectAsState()
    val formatLocked by viewModel.formatLocked.collectAsState()
    val popularTags by viewModel.popularTags.collectAsState()
    val selectedSort by viewModel.selectedSort.collectAsState()
    val tab by viewModel.tab.collectAsState()
    val isSearchTab = tab == ToneTab.SEARCH
    val modelsForTone by viewModel.modelsForTone.collectAsState()
    val localFiles by viewModel.localFiles.collectAsState()
    val modelDownloadProgress by viewModel.modelDownloadProgress.collectAsState()
    val hasSourcePlugin = sourcePluginIndex >= 0

    var showFilterSheet by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }

    LaunchedEffect(sourcePluginIndex, sourceSlot) {
        viewModel.setSourcePlugin(sourcePluginIndex, sourceSlot)
    }

    LaunchedEffect(initialTag, initialGear, initialPlatform) {
        viewModel.initFilters(initialTag, initialGear, initialPlatform, lockFormat = sourcePluginIndex >= 0)
    }

    LaunchedEffect(Unit) {
        viewModel.downloadStatus.collect { status ->
            snackbarHostState.showSnackbar(status)
        }
    }

    // A tone picked in TONE3000's own catalog (Select flow)
    LaunchedEffect(Unit) {
        viewModel.openTone.collect { tone -> onNavigateToDetail(tone, selectedArchitecture.value) }
    }

    LaunchedEffect(Unit) {
        viewModel.toastMessage.collect { msg ->
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
        }
    }

    var searchQuery by remember { mutableStateOf("") }

    // A locked format and the default A2 are not choices the user made; the
    // user's own lists only filter by gear and format.
    val activeFilterCount = listOfNotNull(
        selectedGear,
        selectedPlatform.takeUnless { formatLocked }
    ).size + if (!isSearchTab) 0 else listOfNotNull(
        selectedArchitecture.takeUnless { it == Architecture.A2 },
        true.takeIf { calibratedOnly },
        true.takeIf { verifiedOnly }
    ).size + selectedTags.size + selectedSizes.size

    val startSelect = {
        Tone3000Auth.startSelect(context, viewModel.selectFlowFormat(), selectedArchitecture.value)
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = {
            // TONE3000's own catalog: always a way to the whole library,
            // whatever the in-app search and filters show.
            if (isAuthenticated) {
                ExtendedFloatingActionButton(
                    onClick = startSelect,
                    icon = { Icon(Icons.Default.Explore, contentDescription = null) },
                    text = { Text("Browse TONE3000") }
                )
            }
        },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("TONE3000", fontWeight = FontWeight.Bold)
                        if (isAuthenticated) {
                            Text(
                                text = user?.displayName() ?: "Signed in",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (isAuthenticated) {
                        AccountMenu(
                            user = user,
                            onOpenProfile = { context.openUrl(it) },
                            onLogout = { viewModel.logout() }
                        )
                    } else {
                        TextButton(onClick = { Tone3000Auth.startLogin(context) }) {
                            Text("Sign in")
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            // Search Bar Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                TextField(
                    value = searchQuery,
                    onValueChange = {
                        searchQuery = it
                        viewModel.onQueryChanged(it)
                    },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text(if (isSearchTab) "Search tones..." else "Filter by title...") },
                    leadingIcon = {
                        Icon(
                            Icons.Default.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(24.dp),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent
                    )
                )

                // Filter button with badge
                Box {
                    IconButton(onClick = {
                        viewModel.loadPopularTags()
                        showFilterSheet = true
                    }) {
                        Icon(
                            Icons.Default.FilterList,
                            contentDescription = "Filters",
                            tint = if (activeFilterCount > 0) MaterialTheme.colorScheme.primary
                                   else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (activeFilterCount > 0) {
                        Badge(
                            modifier = Modifier.align(Alignment.TopEnd).offset(x = (-4).dp, y = 4.dp)
                        ) {
                            Text("$activeFilterCount")
                        }
                    }
                }

                // Sort button; the user's own lists have a fixed order
                if (isSearchTab) Box {
                    IconButton(onClick = { showSortMenu = true }) {
                        Icon(
                            Icons.Default.Sort,
                            contentDescription = "Sort",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    DropdownMenu(
                        expanded = showSortMenu,
                        onDismissRequest = { showSortMenu = false }
                    ) {
                        val effectiveSort = viewModel.effectiveSort()
                        listOf(
                            TonesSort.TRENDING, TonesSort.BEST_MATCH, TonesSort.NEWEST,
                            TonesSort.DOWNLOADS_ALL_TIME, TonesSort.OLDEST
                        ).forEach { sort ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = sort.displayName,
                                        fontWeight = if (effectiveSort == sort) FontWeight.Bold else FontWeight.Normal
                                    )
                                },
                                onClick = {
                                    showSortMenu = false
                                    viewModel.setSort(sort)
                                },
                                leadingIcon = {
                                    if (effectiveSort == sort) {
                                        Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                                    }
                                }
                            )
                        }
                    }
                }
            }

            TabRow(
                selectedTabIndex = tab.ordinal,
                containerColor = MaterialTheme.colorScheme.surface
            ) {
                ToneTab.values().forEach { t ->
                    // Not Tab(text = ...): its 16dp side padding clips
                    // "Downloaded" on a phone.
                    Tab(
                        selected = tab == t,
                        onClick = { viewModel.selectTab(t) },
                        selectedContentColor = MaterialTheme.colorScheme.primary,
                        unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.height(48.dp)
                    ) {
                        Text(
                            text = t.label,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                    }
                }
            }

            // Content area
            if (!isAuthenticated && tones.isEmpty() && !isLoading) {
                // Login prompt
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                        modifier = Modifier.padding(32.dp)
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.size(80.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Default.MusicNote,
                                    contentDescription = null,
                                    modifier = Modifier.size(40.dp),
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                        }
                        Text(
                            text = "TONE3000: NAM captures and IRs",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Guitar RackCraft connects to TONE3000, a massive library of Neural Amp " +
                                "Modeler (NAM) captures and IRs of real analog gear, created by a global " +
                                "community of musicians. Sign in with your email to browse and download.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.widthIn(max = 320.dp)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Button(
                            onClick = { Tone3000Auth.startLogin(context) },
                            modifier = Modifier.fillMaxWidth(0.7f),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("Sign in")
                        }
                    }
                }
            } else if (error != null && tones.isEmpty()) {
                // Error state
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.padding(32.dp)
                    ) {
                        Text(
                            text = error ?: "Something went wrong",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium
                        )
                        FilledTonalButton(onClick = { viewModel.searchTones(searchQuery) }) {
                            Text("Retry")
                        }
                    }
                }
            } else if (tones.isEmpty() && !isLoading) {
                // Nothing matched
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.padding(32.dp)
                    ) {
                        Text(
                            text = when {
                                activeFilterCount > 0 || searchQuery.isNotBlank() -> "No tones found"
                                tab == ToneTab.FAVORITES -> "No favorites yet. Tap the heart on a tone to add it here."
                                tab == ToneTab.DOWNLOADED -> "Tones you download from TONE3000 show up here."
                                tab == ToneTab.CREATED -> "Tones you publish on TONE3000 show up here."
                                else -> "No tones found"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            textAlign = TextAlign.Center
                        )
                        if (activeFilterCount > 0) {
                            FilledTonalButton(onClick = { viewModel.clearFilters() }) {
                                Text("Clear filters")
                            }
                        }
                    }
                }
            } else {
                // Tone list
                val listState = rememberLazyListState()

                val shouldLoadMore = remember {
                    derivedStateOf {
                        val lastVisibleItem = listState.layoutInfo.visibleItemsInfo.lastOrNull()
                        lastVisibleItem != null && lastVisibleItem.index >= tones.size - 5
                    }
                }

                LaunchedEffect(shouldLoadMore.value) {
                    if (shouldLoadMore.value) {
                        viewModel.loadNextPage()
                    }
                }

                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    // The bottom padding scrolls the last tone clear of the FAB.
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 88.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(items = tones) { tone ->
                        ToneItem(
                            tone = tone,
                            architecture = selectedArchitecture,
                            onDownload = { viewModel.requestModelList(tone) },
                            onClick = { onNavigateToDetail(tone, selectedArchitecture.value) }
                        )
                    }

                    if (isLoading) {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(24.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(32.dp),
                                    strokeWidth = 3.dp
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Filter bottom sheet
    if (showFilterSheet) {
        ModalBottomSheet(
            onDismissRequest = { showFilterSheet = false },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 32.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Filters", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    if (activeFilterCount > 0) {
                        TextButton(onClick = { viewModel.clearFilters() }) {
                            Text("Clear All")
                        }
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))

                FilterSection(title = "Format") {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Platform.values().forEach { platform ->
                            FilterChip(
                                selected = selectedPlatform == platform,
                                enabled = !formatLocked || selectedPlatform == platform,
                                onClick = { viewModel.setPlatformFilter(if (selectedPlatform == platform) null else platform) },
                                label = { Text(platform.displayName) }
                            )
                        }
                    }
                    if (formatLocked) {
                        Text(
                            text = "Set by the plugin slot you came from",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                }

                FilterSection(title = "Gear") {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Gear.values().forEach { gear ->
                            FilterChip(
                                selected = selectedGear == gear.value,
                                onClick = { viewModel.setGearFilter(if (selectedGear == gear.value) null else gear.value) },
                                label = { Text(gear.displayName) }
                            )
                        }
                    }
                }

                if (isSearchTab && (selectedPlatform == null || selectedPlatform == Platform.NAM)) {
                    FilterSection(title = "NAM architecture") {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Architecture.values().forEach { architecture ->
                                FilterChip(
                                    selected = selectedArchitecture == architecture,
                                    onClick = { viewModel.setArchitectureFilter(architecture) },
                                    label = { Text(architecture.displayName) }
                                )
                            }
                        }
                    }

                    FilterSection(title = "Model size") {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            ModelSize.values().forEach { size ->
                                FilterChip(
                                    selected = selectedSizes.contains(size.value),
                                    onClick = { viewModel.toggleSize(size.value) },
                                    label = { Text(size.displayName) }
                                )
                            }
                        }
                    }
                }

                if (isSearchTab && (popularTags.isNotEmpty() || selectedTags.isNotEmpty())) {
                    FilterSection(title = "Tags") {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            // Selected first, so they stay visible while the list loads.
                            (selectedTags + popularTags).forEach { tag ->
                                FilterChip(
                                    selected = selectedTags.contains(tag),
                                    onClick = { viewModel.toggleTag(tag) },
                                    label = { Text(tag) }
                                )
                            }
                        }
                    }
                }

                if (isSearchTab) FilterSection(title = "Only") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = calibratedOnly,
                            onClick = { viewModel.setCalibratedOnly(!calibratedOnly) },
                            label = { Text("Calibrated") }
                        )
                        FilterChip(
                            selected = verifiedOnly,
                            onClick = { viewModel.setVerifiedOnly(!verifiedOnly) },
                            label = { Text("Verified creators") }
                        )
                    }
                }
            }
        }
    }

    // Model selection bottom sheet
    modelsForTone?.let { (tone, models) ->
        ModalBottomSheet(
            onDismissRequest = { viewModel.dismissModelDialog() },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 32.dp)
            ) {
                Text(
                    text = "Select Model",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = tone.title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(16.dp))

                LazyColumn(
                    modifier = Modifier.heightIn(max = 400.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(models) { model ->
                        val isDownloaded = model.id in localFiles.modelIds
                        ModelSelectionItem(
                            model = model,
                            tone = tone,
                            isDownloaded = isDownloaded,
                            hasSourcePlugin = hasSourcePlugin,
                            downloadProgress = modelDownloadProgress[model.id],
                            onDelete = { viewModel.deleteModel(tone, model) },
                            onSelect = {
                                if (isDownloaded && hasSourcePlugin) {
                                    viewModel.loadModelToPlugin(tone, model)
                                } else if (!isDownloaded) {
                                    viewModel.downloadTone(tone, model)
                                }
                            }
                        )
                    }
                    otherLocalFiles(localFiles.otherFiles) { viewModel.deleteLocalFile(tone, it) }
                }
            }
        }
    }
}

@Composable
private fun FilterSection(title: String, content: @Composable () -> Unit) {
    Column(modifier = Modifier.padding(bottom = 16.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(bottom = 8.dp)
        )
        content()
    }
}

@Composable
private fun ModelSelectionItem(
    model: Model,
    tone: Tone,
    isDownloaded: Boolean = false,
    hasSourcePlugin: Boolean = false,
    downloadProgress: ModelDownloadProgress? = null,
    onDelete: () -> Unit,
    onSelect: () -> Unit
) {
    val isInProgress = downloadProgress?.isInProgress == true
    val isClickable = !isInProgress && (!isDownloaded || hasSourcePlugin)
    Card(
        modifier = Modifier.fillMaxWidth().clickable(enabled = isClickable, onClick = onSelect),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        ),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = model.name,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        model.size?.let {
                            ToneBadge(
                                text = ModelSize.fromString(it),
                                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                        model.formatValue(tone)?.let {
                            ToneBadge(
                                text = Platform.fromString(it),
                                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                        model.architecture_version?.let {
                            ToneBadge(
                                text = Architecture.fromString(it),
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                    }
                }
                if (isDownloaded && !isInProgress) DeleteFromDeviceButton(onDelete)
                when {
                    isInProgress -> {
                        FilledIconButton(
                            onClick = {},
                            enabled = false,
                            modifier = Modifier.size(36.dp),
                            colors = IconButtonDefaults.filledIconButtonColors(
                                disabledContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)
                            )
                        ) {
                            Icon(
                                Icons.Default.Download,
                                contentDescription = "Downloading",
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    isDownloaded && hasSourcePlugin -> {
                        FilledIconButton(
                            onClick = onSelect,
                            modifier = Modifier.size(36.dp),
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = Color(0xFF4CAF50)
                            )
                        ) {
                            Icon(
                                Icons.Default.PlayArrow,
                                contentDescription = "Load",
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    isDownloaded -> {
                        FilledIconButton(
                            onClick = {},
                            enabled = false,
                            modifier = Modifier.size(36.dp),
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant
                            )
                        ) {
                            Icon(
                                Icons.Default.Check,
                                contentDescription = "Downloaded",
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    else -> {
                        FilledIconButton(
                            onClick = onSelect,
                            modifier = Modifier.size(36.dp),
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.primary
                            )
                        ) {
                            Icon(
                                Icons.Default.Download,
                                contentDescription = "Download",
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
            downloadProgress?.let { ModelDownloadProgressBar(it) }
        }
    }
}

@Composable
fun ModelDownloadProgressBar(state: ModelDownloadProgress) {
    val barColor = when {
        state.isError -> MaterialTheme.colorScheme.error
        state.isComplete -> Color(0xFF4CAF50)
        else -> MaterialTheme.colorScheme.primary
    }
    val textColor = when {
        state.isError -> MaterialTheme.colorScheme.error
        state.isComplete -> Color(0xFF4CAF50)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = state.stepLabel,
            style = MaterialTheme.typography.labelSmall,
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 6.dp)
        )
        if (state.progress != null) {
            val animated by animateFloatAsState(
                targetValue = state.progress.coerceIn(0f, 1f),
                label = "modelDownloadProgress"
            )
            LinearProgressIndicator(
                progress = animated,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp),
                color = barColor,
                trackColor = barColor.copy(alpha = 0.2f)
            )
        } else {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp),
                color = barColor,
                trackColor = barColor.copy(alpha = 0.2f)
            )
        }
    }
}

@Composable
fun ToneItem(
    tone: Tone,
    architecture: Architecture?,
    onDownload: () -> Unit,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        )
    ) {
        Row(
            modifier = Modifier
                .padding(10.dp)
                .height(IntrinsicSize.Min),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Thumbnail
            val imageUrl = tone.images?.firstOrNull() ?: tone.user?.avatar_url
            Box(
                modifier = Modifier
                    .size(88.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
            ) {
                AsyncImage(
                    model = ImageRequest.Builder(LocalContext.current)
                        .data(imageUrl)
                        .size(256, 256)
                        .crossfade(true)
                        .build(),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
                // Platform badge overlay
                tone.formatValue()?.let { format ->
                    Surface(
                        color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.85f),
                        shape = RoundedCornerShape(bottomStart = 10.dp, topEnd = 0.dp),
                        modifier = Modifier.align(Alignment.TopEnd)
                    ) {
                        Text(
                            text = Platform.fromString(format),
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.inverseOnSurface
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            // Info
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = tone.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                CreatorLine(user = tone.user, avatarSize = 18.dp, style = MaterialTheme.typography.bodySmall)

                Spacer(modifier = Modifier.weight(1f))

                // Tags row
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    tone.gear?.let { gear ->
                        ToneBadge(
                            text = Gear.fromString(gear),
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                    Text(
                        text = tone.fileCountLabel(architecture),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Download button
            FilledIconButton(
                onClick = onDownload,
                modifier = Modifier.size(40.dp),
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer
                )
            ) {
                Icon(
                    Icons.Default.Download,
                    contentDescription = "Download",
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
        }
    }
}

@Composable
fun ToneBadge(text: String, containerColor: Color, contentColor: Color) {
    Surface(
        color = containerColor,
        shape = RoundedCornerShape(6.dp)
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            color = contentColor
        )
    }
}

@Composable
private fun AccountMenu(user: User?, onOpenProfile: (String) -> Unit, onLogout: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            CreatorAvatar(url = user?.avatar_url, size = 32.dp)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            Text(
                text = user?.let { "Signed in as ${it.displayName()}" } ?: "Signed in",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )
            user?.url?.let { url ->
                DropdownMenuItem(
                    text = { Text("Your TONE3000 profile") },
                    leadingIcon = { Icon(Icons.Default.OpenInNew, contentDescription = null) },
                    onClick = {
                        expanded = false
                        onOpenProfile(url)
                    }
                )
            }
            DropdownMenuItem(
                text = { Text("Log out") },
                leadingIcon = { Icon(Icons.Default.ExitToApp, contentDescription = null) },
                onClick = {
                    expanded = false
                    onLogout()
                }
            )
        }
    }
}

/** A user's avatar, or a placeholder when they have none. */
@Composable
fun CreatorAvatar(url: String?, size: Dp) {
    if (url != null) {
        AsyncImage(
            model = ImageRequest.Builder(LocalContext.current)
                .data(url)
                .size(128, 128)
                .crossfade(true)
                .build(),
            contentDescription = null,
            modifier = Modifier.size(size).clip(CircleShape),
            contentScale = ContentScale.Crop
        )
    } else {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(size)) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Default.Person,
                    contentDescription = null,
                    modifier = Modifier.size(size * 0.6f),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
        }
    }
}

/** Creator attribution: avatar, display name (or username), verified mark. */
@Composable
fun CreatorLine(user: EmbeddedUser?, avatarSize: Dp, style: TextStyle) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        CreatorAvatar(url = user?.avatar_url, size = avatarSize)
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = user?.displayName() ?: "Unknown",
            style = style,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
        if (user?.is_verified == true) {
            Spacer(modifier = Modifier.width(4.dp))
            Icon(
                Icons.Default.Verified,
                contentDescription = "Verified creator",
                modifier = Modifier.size(avatarSize * 0.8f),
                tint = MaterialTheme.colorScheme.primary
            )
        }
    }
}

/** Open a TONE3000 page in the browser. */
fun Context.openUrl(url: String) {
    try {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(this, "No browser to open $url", Toast.LENGTH_LONG).show()
    }
}

@Composable
fun DeleteFromDeviceButton(onDelete: () -> Unit) {
    IconButton(onClick = onDelete) {
        Icon(
            Icons.Default.Delete,
            contentDescription = "Delete from device",
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * A tone's files on the device that are none of its listed models, e.g. of
 * an architecture not listed: deletable here too, so nothing is left that
 * only the plugin's own file list shows.
 */
fun LazyListScope.otherLocalFiles(
    fileNames: List<String>,
    modifier: Modifier = Modifier,
    onDelete: (String) -> Unit
) {
    if (fileNames.isEmpty()) return
    item {
        Text(
            text = "Other files on this device",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier.padding(top = 8.dp)
        )
    }
    items(fileNames) { name ->
        Card(
            modifier = modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
            ),
            shape = RoundedCornerShape(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = name.substringBeforeLast('.').replace('_', ' '),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f)
                )
                DeleteFromDeviceButton { onDelete(name) }
            }
        }
    }
}
