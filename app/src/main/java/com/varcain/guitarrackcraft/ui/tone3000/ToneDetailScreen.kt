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

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import coil.request.ImageRequest
import java.text.NumberFormat

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ToneDetailScreen(
    toneId: String,
    initialTone: Tone? = null,
    onNavigateBack: () -> Unit,
    sourcePluginIndex: Int = -1,
    sourceSlot: String? = null,
    architecture: String? = null,
    viewModel: ToneDetailViewModel = viewModel()
) {
    val tone by viewModel.tone.collectAsState()
    val models by viewModel.models.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val error by viewModel.error.collectAsState()
    val modelsError by viewModel.modelsError.collectAsState()
    val localFiles by viewModel.localFiles.collectAsState()
    val modelDownloadProgress by viewModel.modelDownloadProgress.collectAsState()
    val hasSourcePlugin = sourcePluginIndex >= 0
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(sourcePluginIndex, sourceSlot) {
        viewModel.setSourcePlugin(sourcePluginIndex, sourceSlot)
    }

    LaunchedEffect(toneId, initialTone, architecture) {
        if (initialTone != null) {
            viewModel.setTone(initialTone)
        }
        viewModel.loadToneDetail(toneId, architecture)
    }

    LaunchedEffect(Unit) {
        viewModel.downloadStatus.collect { status ->
            snackbarHostState.showSnackbar(status)
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        if (isLoading && tone == null) {
            Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(strokeWidth = 3.dp)
            }
        } else if (error != null && tone == null) {
            Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = error!!,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    FilledTonalButton(onClick = { viewModel.loadToneDetail(toneId, architecture) }) {
                        Text("Retry")
                    }
                }
            }
        } else {
            tone?.let { currentTone ->
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                ) {
                    // Hero image with gradient overlay and back button
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(260.dp)
                        ) {
                            // Image
                            val imageUrl = currentTone.images?.firstOrNull()
                                ?: currentTone.user?.avatar_url
                            if (imageUrl != null) {
                                AsyncImage(
                                    model = ImageRequest.Builder(context)
                                        .data(imageUrl)
                                        .size(800, 520)
                                        .crossfade(true)
                                        .build(),
                                    contentDescription = null,
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(MaterialTheme.colorScheme.surfaceVariant)
                                )
                            }

                            // Gradient overlay bottom
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(120.dp)
                                    .align(Alignment.BottomCenter)
                                    .background(
                                        Brush.verticalGradient(
                                            colors = listOf(
                                                Color.Transparent,
                                                MaterialTheme.colorScheme.surface
                                            )
                                        )
                                    )
                            )

                            // Gradient overlay top for back button visibility
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(80.dp)
                                    .align(Alignment.TopCenter)
                                    .background(
                                        Brush.verticalGradient(
                                            colors = listOf(
                                                Color.Black.copy(alpha = 0.4f),
                                                Color.Transparent
                                            )
                                        )
                                    )
                            )

                            // Back button
                            IconButton(
                                onClick = onNavigateBack,
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(8.dp)
                            ) {
                                Icon(
                                    Icons.Default.ArrowBack,
                                    contentDescription = "Back",
                                    tint = Color.White
                                )
                            }

                            Row(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(8.dp)
                            ) {
                                IconButton(onClick = { viewModel.toggleFavorite() }) {
                                    Icon(
                                        if (currentTone.is_favorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                        contentDescription = if (currentTone.is_favorite) "Remove from favorites" else "Add to favorites",
                                        tint = if (currentTone.is_favorite) Color(0xFFFF5A79) else Color.White
                                    )
                                }
                                IconButton(onClick = { context.openUrl(currentTone.url) }) {
                                    Icon(
                                        Icons.Default.OpenInNew,
                                        contentDescription = "Open on TONE3000",
                                        tint = Color.White
                                    )
                                }
                            }

                            // Title overlaid at bottom
                            Column(
                                modifier = Modifier
                                    .align(Alignment.BottomStart)
                                    .padding(horizontal = 16.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    text = currentTone.title,
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }

                    // Author and tags
                    item {
                        Column(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CreatorLine(
                                user = currentTone.user,
                                avatarSize = 24.dp,
                                style = MaterialTheme.typography.bodyMedium
                            )

                            currentTone.makes?.takeIf { it.isNotEmpty() }?.let { makes ->
                                Text(
                                    text = makes.joinToString(", ") { it.name },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }

                            // Tags
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                currentTone.formatValue()?.let { format ->
                                    ToneBadge(
                                        text = Platform.fromString(format),
                                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                                    )
                                }
                                currentTone.gear?.let { gear ->
                                    ToneBadge(
                                        text = Gear.fromString(gear),
                                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                                    )
                                }
                                currentTone.sizesLabel()?.let { size ->
                                    ToneBadge(
                                        text = size,
                                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                        contentColor = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                    }

                    // Stats row
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 16.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly
                        ) {
                            StatItem(
                                icon = Icons.Default.Layers,
                                value = currentTone.fileCountLabel(Architecture.fromValue(architecture)).substringBefore(' '),
                                label = if (currentTone.isIr()) "IRs" else "Models"
                            )
                            StatItem(
                                icon = Icons.Default.CloudDownload,
                                value = NumberFormat.getIntegerInstance().format(currentTone.downloads_count),
                                label = "Downloads"
                            )
                            StatItem(
                                icon = Icons.Default.Favorite,
                                value = NumberFormat.getIntegerInstance().format(currentTone.favorites_count),
                                label = "Favorites"
                            )
                        }
                    }

                    // Divider
                    item {
                        Divider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            color = MaterialTheme.colorScheme.outlineVariant
                        )
                    }

                    // Description
                    if (!currentTone.description.isNullOrBlank()) {
                        item {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Text(
                                    text = "About",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = currentTone.description,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    lineHeight = MaterialTheme.typography.bodyMedium.lineHeight
                                )
                            }
                        }
                    }

                    currentTone.tags?.takeIf { it.isNotEmpty() }?.let { tags ->
                        item {
                            FlowRow(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                tags.forEach { tag ->
                                    ToneBadge(
                                        text = tag.name,
                                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }

                    // Models header
                    item {
                        Text(
                            text = if (currentTone.isIr()) "IRs" else "Models",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 12.dp)
                        )
                    }

                    // Models list or error
                    if (modelsError != null) {
                        item {
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.4f)
                                ),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = modelsError!!,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    if (modelsError!!.startsWith("Sign in")) {
                                        Button(
                                            onClick = {
                                                Tone3000Auth.startLogin(context)
                                            },
                                            shape = RoundedCornerShape(12.dp)
                                        ) {
                                            Icon(Icons.Default.Person, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text("Sign in to TONE3000")
                                        }
                                    }
                                }
                            }
                        }
                    } else if (models.isEmpty() && isLoading) {
                        item {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(24.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(32.dp),
                                    strokeWidth = 3.dp
                                )
                            }
                        }
                    } else {
                        items(models) { model ->
                            val isDownloaded = model.id in localFiles.modelIds
                            ModelItem(
                                model = model,
                                tone = currentTone,
                                isDownloaded = isDownloaded,
                                hasSourcePlugin = hasSourcePlugin,
                                downloadProgress = modelDownloadProgress[model.id],
                                onDelete = { viewModel.deleteModel(currentTone, model) },
                                onDownload = {
                                    if (isDownloaded && hasSourcePlugin) {
                                        viewModel.loadModelToPlugin(currentTone, model)
                                    } else if (!isDownloaded) {
                                        viewModel.downloadModel(currentTone, model)
                                    }
                                }
                            )
                        }
                    }
                    otherLocalFiles(localFiles.otherFiles, Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                        viewModel.deleteLocalFile(currentTone, it)
                    }

                    item {
                        Spacer(modifier = Modifier.height(32.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun StatItem(icon: ImageVector, value: String, label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(
            icon,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.primary
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
fun ModelItem(
    model: Model,
    tone: Tone,
    isDownloaded: Boolean = false,
    hasSourcePlugin: Boolean = false,
    downloadProgress: ModelDownloadProgress? = null,
    onDelete: () -> Unit,
    onDownload: () -> Unit
) {
    val isInProgress = downloadProgress?.isInProgress == true
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        ),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .padding(12.dp)
                    .fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = model.name,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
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
                            modifier = Modifier.size(40.dp),
                            colors = IconButtonDefaults.filledIconButtonColors(
                                disabledContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)
                            )
                        ) {
                            Icon(
                                Icons.Default.Download,
                                contentDescription = "Downloading",
                                modifier = Modifier.size(20.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    isDownloaded && hasSourcePlugin -> {
                        FilledIconButton(
                            onClick = onDownload,
                            modifier = Modifier.size(40.dp),
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = Color(0xFF4CAF50)
                            )
                        ) {
                            Icon(
                                Icons.Default.PlayArrow,
                                contentDescription = "Load",
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    isDownloaded -> {
                        FilledIconButton(
                            onClick = {},
                            enabled = false,
                            modifier = Modifier.size(40.dp),
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant
                            )
                        ) {
                            Icon(
                                Icons.Default.Check,
                                contentDescription = "Downloaded",
                                modifier = Modifier.size(20.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    else -> {
                        FilledIconButton(
                            onClick = onDownload,
                            modifier = Modifier.size(40.dp),
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.primary
                            )
                        ) {
                            Icon(
                                Icons.Default.Download,
                                contentDescription = "Download",
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
            downloadProgress?.let { ModelDownloadProgressBar(it) }
        }
    }
}
