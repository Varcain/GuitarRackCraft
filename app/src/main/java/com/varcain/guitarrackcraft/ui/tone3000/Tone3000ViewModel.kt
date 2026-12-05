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

import android.app.Application
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.varcain.guitarrackcraft.engine.NativeEngine
import com.varcain.guitarrackcraft.engine.RackManager
import com.varcain.guitarrackcraft.engine.X11Bridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

class Tone3000ViewModel(application: Application) : AndroidViewModel(application) {
    private val tokenManager = TokenManager(application)
    private val api = Tone3000Api(tokenManager)

    private val _downloadStatus = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val downloadStatus = _downloadStatus.asSharedFlow()

    private val _toastMessage = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val toastMessage = _toastMessage.asSharedFlow()

    private val _tones = MutableStateFlow<List<Tone>>(emptyList())
    val tones: StateFlow<List<Tone>> = _tones

    private val _tab = MutableStateFlow(ToneTab.SEARCH)
    val tab: StateFlow<ToneTab> = _tab

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    private val _user = MutableStateFlow<User?>(null)
    val user: StateFlow<User?> = _user

    private val _isAuthenticated = MutableStateFlow(tokenManager.hasTokens())
    val isAuthenticated: StateFlow<Boolean> = _isAuthenticated

    // Search filters, all applied by /tones/search
    private val _selectedPlatform = MutableStateFlow<Platform?>(null)
    val selectedPlatform: StateFlow<Platform?> = _selectedPlatform

    /** Set when the plugin slot TONE3000 was opened from takes only one format. */
    private val _formatLocked = MutableStateFlow(false)
    val formatLocked: StateFlow<Boolean> = _formatLocked

    private val _selectedGear = MutableStateFlow<String?>(null)
    val selectedGear: StateFlow<String?> = _selectedGear

    private val _selectedTags = MutableStateFlow<Set<String>>(emptySet())
    val selectedTags: StateFlow<Set<String>> = _selectedTags

    /** Most used TONE3000 tags, fetched when the filters are first opened. */
    private val _popularTags = MutableStateFlow<List<String>>(emptyList())
    val popularTags: StateFlow<List<String>> = _popularTags

    private val _selectedSizes = MutableStateFlow<Set<String>>(emptySet())
    val selectedSizes: StateFlow<Set<String>> = _selectedSizes

    /** The API has no "any": omitting architecture means A2, so A2 is the default. */
    private val _selectedArchitecture = MutableStateFlow(Architecture.A2)
    val selectedArchitecture: StateFlow<Architecture> = _selectedArchitecture

    private val _calibratedOnly = MutableStateFlow(false)
    val calibratedOnly: StateFlow<Boolean> = _calibratedOnly

    private val _verifiedOnly = MutableStateFlow(false)
    val verifiedOnly: StateFlow<Boolean> = _verifiedOnly

    /** null: the API's default, trending, or best match for a text query. */
    private val _selectedSort = MutableStateFlow<TonesSort?>(null)
    val selectedSort: StateFlow<TonesSort?> = _selectedSort

    /** A tone picked on TONE3000 (Select flow), for the screen to open. */
    private val _openTone = MutableSharedFlow<Tone>(extraBufferCapacity = 1)
    val openTone = _openTone.asSharedFlow()

    // Model selection dialog
    private val _modelsForTone = MutableStateFlow<Pair<Tone, List<Model>>?>(null)
    val modelsForTone: StateFlow<Pair<Tone, List<Model>>?> = _modelsForTone

    // Source plugin tracking
    private var _sourcePluginIndex: Int = -1
    val sourcePluginIndex: Int get() = _sourcePluginIndex

    // Source slot (URI fragment) for multi-slot plugins like NeuralRack
    private var _sourceSlot: String? = null

    /** Files on the device of the tone in the model sheet. */
    private val _localFiles = MutableStateFlow(LocalToneFiles())
    val localFiles: StateFlow<LocalToneFiles> = _localFiles

    /** Per-model download/save/load progress keyed by model.id. */
    private val _modelDownloadProgress = MutableStateFlow<Map<String, ModelDownloadProgress>>(emptyMap())
    val modelDownloadProgress: StateFlow<Map<String, ModelDownloadProgress>> = _modelDownloadProgress

    fun setSourcePlugin(index: Int, slot: String?) {
        _sourcePluginIndex = index
        _sourceSlot = slot
    }

    private var currentPage = 1
    private var totalPages = 1
    private var currentQuery = ""
    private var searchJob: Job? = null
    private var pageJob: Job? = null
    private var filtersInitialized = false

    /**
     * Apply the filters the screen was opened with, once: the screen comes
     * back into composition when the user returns from a tone's details, and
     * must keep their filters and results then.
     */
    fun initFilters(initialTag: String?, initialGear: String?, initialPlatform: String?, lockFormat: Boolean) {
        if (filtersInitialized) {
            // Back from a tone's page, which may have (un)favorited it
            if (_tab.value != ToneTab.SEARCH) searchTones()
            return
        }
        filtersInitialized = true
        _selectedGear.value = when (initialGear) {
            "ir" -> null  // ir is not a gear any more, it is format=ir
            "full-rig" -> "amp-cab"
            else -> initialGear
        }
        _selectedPlatform.value = initialPlatform?.let { platformValue ->
            Platform.values().find { it.value.equals(platformValue, ignoreCase = true) }
        } ?: if (initialGear == "ir") Platform.IR else null
        // A plugin slot only loads its own format, so don't offer others.
        _formatLocked.value = lockFormat && _selectedPlatform.value != null
        _selectedTags.value = initialTag?.split(",")?.toSet() ?: emptySet()
        searchTones()
    }

    init {
        // searchTones() will be called by initFilters or default search
        if (_isAuthenticated.value) {
            fetchUser()
        }

        // Listen for the sign-in redirect
        viewModelScope.launch {
            Tone3000CallbackHandler.authFlow.collectLatest { redirect ->
                completeLogin(redirect)
            }
        }
    }

    private fun handleApiError(e: Exception, prefix: String) {
        // A failed refresh clears the tokens: the session is over, so show
        // the sign-in prompt instead of an error.
        if (e is ApiException && e.code == 401 && !tokenManager.hasTokens()) {
            _isAuthenticated.value = false
            _user.value = null
            _tones.value = emptyList()
        }
        val msg = "$prefix: ${e.tone3000Message()}"
        _error.value = msg
        // An empty list shows the error in place; otherwise tell the user.
        if (_tones.value.isNotEmpty()) _toastMessage.tryEmit(msg)
    }

    fun selectTab(tab: ToneTab) {
        if (_tab.value == tab) return
        _tab.value = tab
        _tones.value = emptyList()
        searchTones()
    }

    fun setGearFilter(gear: String?) {
        _selectedGear.value = if (gear == "full-rig") "amp-cab" else gear
        searchTones()
    }

    fun setPlatformFilter(platform: Platform?) {
        if (_formatLocked.value) return
        _selectedPlatform.value = platform
        searchTones()
    }

    fun toggleTag(tag: String) {
        _selectedTags.value = _selectedTags.value.let { if (tag in it) it - tag else it + tag }
        searchTones()
    }

    fun toggleSize(size: String) {
        _selectedSizes.value = _selectedSizes.value.let { if (size in it) it - size else it + size }
        searchTones()
    }

    fun setArchitectureFilter(architecture: Architecture) {
        _selectedArchitecture.value = architecture
        searchTones()
    }

    fun setCalibratedOnly(only: Boolean) {
        _calibratedOnly.value = only
        searchTones()
    }

    fun setVerifiedOnly(only: Boolean) {
        _verifiedOnly.value = only
        searchTones()
    }

    fun setSort(sort: TonesSort?) {
        _selectedSort.value = sort
        searchTones()
    }

    /** The sort the results are in: the chosen one, or the API's default. */
    fun effectiveSort(): TonesSort =
        _selectedSort.value ?: if (currentQuery.isBlank()) TonesSort.TRENDING else TonesSort.BEST_MATCH

    fun clearFilters() {
        _selectedGear.value = null
        if (!_formatLocked.value) _selectedPlatform.value = null
        _selectedTags.value = emptySet()
        _selectedSizes.value = emptySet()
        _selectedArchitecture.value = Architecture.A2
        _calibratedOnly.value = false
        _verifiedOnly.value = false
        searchTones()
    }

    fun loadPopularTags() {
        if (_popularTags.value.isNotEmpty() || !tokenManager.hasTokens()) return
        viewModelScope.launch {
            try {
                // Tags like "nam" or "ir" only repeat the format filter.
                val formats = Platform.values().map { it.value }
                _popularTags.value = withContext(Dispatchers.IO) { api.getPopularTags() }
                    .map { it.name }
                    .filter { it.lowercase() !in formats }
            } catch (e: Exception) {
                Log.w("Tone3000ViewModel", "Couldn't load tags: ${e.message}")
            }
        }
    }

    fun requestModelList(tone: Tone) {
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val architecture = _selectedArchitecture.value
                val pageSize = tone.modelCountFor(architecture).coerceIn(10, 100)
                val models = withContext(Dispatchers.IO) {
                    api.getModels(tone.id, pageSize, architecture.value)
                }
                if (models.isNullOrEmpty()) {
                    _toastMessage.emit("No models found for this tone")
                } else {
                    val filesDir = getApplication<Application>().filesDir
                    _localFiles.value = withContext(Dispatchers.IO) { ToneFileUtils.scanTone(filesDir, tone, models) }
                    _modelsForTone.value = tone to models
                }
            } catch (e: Exception) {
                handleApiError(e, "Fetch models failed")
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun dismissModelDialog() {
        _modelsForTone.value = null
    }

    fun deleteModel(tone: Tone, model: Model) {
        _modelDownloadProgress.update { it - model.id }
        deleteLocalFile(tone, ToneFileUtils.classifyModel(tone, model).fileName)
    }

    /** Delete one of [tone]'s files from the device. */
    fun deleteLocalFile(tone: Tone, fileName: String) {
        viewModelScope.launch {
            val filesDir = getApplication<Application>().filesDir
            val onDevice = withContext(Dispatchers.IO) {
                ToneFileUtils.deleteLocalFile(filesDir, tone, fileName)
                _modelsForTone.value?.takeIf { it.first.id == tone.id }?.let { (_, models) ->
                    _localFiles.value = ToneFileUtils.scanTone(filesDir, tone, models)
                }
                ToneFileUtils.isToneOnDevice(filesDir, tone)
            }
            if (!onDevice && _tab.value == ToneTab.DOWNLOADED) {
                _tones.value = _tones.value.filter { it.id != tone.id }
            }
        }
    }

    private fun setModelProgress(modelId: String, state: ModelDownloadProgress) {
        _modelDownloadProgress.update { it + (modelId to state) }
    }

    private fun scheduleClearModelProgress(modelId: String, expected: ModelDownloadProgress, delayMs: Long) {
        viewModelScope.launch {
            delay(delayMs)
            _modelDownloadProgress.update { map ->
                if (map[modelId] == expected) map - modelId else map
            }
        }
    }

    fun downloadTone(tone: Tone, model: Model) {
        if (_modelDownloadProgress.value[model.id]?.isInProgress == true) return
        viewModelScope.launch {
            try {
                processDownload(tone, model)
            } catch (e: Exception) {
                val failed = ModelDownloadProgress.failed("Download failed: ${e.tone3000Message()}")
                setModelProgress(model.id, failed)
                scheduleClearModelProgress(model.id, failed, 4000L)
            }
        }
    }

    private suspend fun processDownload(tone: Tone, model: Model) {
        val fileInfo = ToneFileUtils.classifyModel(tone, model)
        val filesDir = getApplication<Application>().filesDir
        val destFile = fileInfo.resolveFile(filesDir)
        destFile.parentFile?.mkdirs()

        val willLoad = _sourcePluginIndex >= 0 && RackManager.getRackPluginInfo(_sourcePluginIndex) != null
        val downloadWeight = if (willLoad) 0.75f else 0.85f

        setModelProgress(model.id, ModelDownloadProgress.connecting())

        var lastEmitNs = 0L
        val success = withContext(Dispatchers.IO) {
            api.downloadFile(model.model_url, destFile) { bytesRead, totalBytes ->
                val now = System.nanoTime()
                val isEdge = bytesRead == 0L || (totalBytes > 0L && bytesRead >= totalBytes)
                if (isEdge || now - lastEmitNs >= 33_000_000L) {
                    lastEmitNs = now
                    setModelProgress(
                        model.id,
                        ModelDownloadProgress.downloading(bytesRead, totalBytes, downloadWeight)
                    )
                }
            }
        }

        if (success) {
            setModelProgress(model.id, ModelDownloadProgress.saving(if (willLoad) 0.85f else 0.95f))

            // If it's AIDA-X, also copy to neural_models so NAM can see it
            if (fileInfo.isAidaX) {
                withContext(Dispatchers.IO) {
                    val neuralDir = File(filesDir, "neural_models")
                    neuralDir.mkdirs()
                    val targetToneDir = File(neuralDir, fileInfo.toneDirName)
                    targetToneDir.mkdirs()
                    destFile.copyTo(File(targetToneDir, destFile.name), overwrite = true)
                }
            }
            _localFiles.value = _localFiles.value.let { it.copy(modelIds = it.modelIds + model.id) }

            // Load into the plugin the browser was opened from, if it's still there
            val done = if (_sourcePluginIndex >= 0 && RackManager.getRackPluginInfo(_sourcePluginIndex) != null) {
                setModelProgress(model.id, ModelDownloadProgress.loading(0.95f))
                loadFileIntoPlugin(_sourcePluginIndex, fileInfo, destFile, _sourceSlot)
                ModelDownloadProgress.completed("Loaded into rack")
            } else {
                ModelDownloadProgress.completed("Downloaded")
            }
            setModelProgress(model.id, done)
            scheduleClearModelProgress(model.id, done, 2200L)
        } else {
            val failed = ModelDownloadProgress.failed("Download failed")
            setModelProgress(model.id, failed)
            scheduleClearModelProgress(model.id, failed, 4000L)
        }
    }

    private fun loadFileIntoPlugin(pluginIndex: Int, fileInfo: ModelFileInfo, file: File, slot: String? = null) {
        val rackPlugin = RackManager.getRackPluginInfo(pluginIndex)
        if (rackPlugin?.format == "VST2" || rackPlugin?.format == "VST3") {
            RackManager.notifyVstTone3000FileSelected(pluginIndex, file.absolutePath)
            return
        }

        val propertyUri = ToneFileUtils.resolvePropertyUri(fileInfo, rackPlugin?.id, slot)
        NativeEngine.getInstance().setPluginFilePath(pluginIndex, propertyUri, file.absolutePath)
        X11Bridge.deliverFileToPluginUI(pluginIndex, propertyUri, file.absolutePath)
        RackManager.notifyModelLoaded(pluginIndex, file.nameWithoutExtension)
    }

    fun loadModelToPlugin(tone: Tone, model: Model) {
        if (_modelDownloadProgress.value[model.id]?.isInProgress == true) return
        viewModelScope.launch {
            val fileInfo = ToneFileUtils.classifyModel(tone, model)
            val filesDir = getApplication<Application>().filesDir
            val destFile = fileInfo.resolveFile(filesDir)

            if (!destFile.exists()) {
                val failed = ModelDownloadProgress.failed("Model file not found on disk")
                setModelProgress(model.id, failed)
                scheduleClearModelProgress(model.id, failed, 3000L)
                return@launch
            }

            if (_sourcePluginIndex < 0) {
                return@launch
            }

            val pluginInfo = RackManager.getRackPluginInfo(_sourcePluginIndex)
            if (pluginInfo == null) {
                val failed = ModelDownloadProgress.failed("Source plugin was removed")
                setModelProgress(model.id, failed)
                scheduleClearModelProgress(model.id, failed, 3000L)
                return@launch
            }

            setModelProgress(model.id, ModelDownloadProgress.loading(0.6f))
            loadFileIntoPlugin(_sourcePluginIndex, fileInfo, destFile, _sourceSlot)
            val done = ModelDownloadProgress.completed("Loaded into rack")
            setModelProgress(model.id, done)
            scheduleClearModelProgress(model.id, done, 2200L)
        }
    }

    private fun fetchUser() {
        viewModelScope.launch {
            try {
                val userResult = withContext(Dispatchers.IO) { api.getUser() }
                _user.value = userResult
            } catch (e: Exception) {
                handleApiError(e, "Couldn't load your TONE3000 account")
            }
        }
    }

    private fun completeLogin(redirect: Uri) {
        // The state ties the redirect to the sign-in this app started (CSRF).
        val verifier = tokenManager.takeLoginVerifier(redirect.getQueryParameter("state"))
        if (verifier == null) {
            Log.w("Tone3000ViewModel", "Ignoring sign-in redirect with unknown state")
            return
        }
        val code = redirect.getQueryParameter("code")
        if (code == null) {
            // canceled=true without a code: TONE3000 was closed before signing in
            val error = redirect.getQueryParameter("error")
            _toastMessage.tryEmit(if (error == null || error == "access_denied") "Sign-in cancelled" else "Sign-in failed: $error")
            return
        }
        // Set when the user picked a tone in the Select flow
        val pickedToneId = redirect.getQueryParameter("tone_id")
        val wasSignedIn = tokenManager.hasTokens()
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val session = withContext(Dispatchers.IO) {
                    api.exchangeCode(code, verifier)
                }
                tokenManager.accessToken = session.access_token
                tokenManager.refreshToken = session.refresh_token
                _isAuthenticated.value = true
                if (!wasSignedIn) {
                    _toastMessage.emit("Signed in to TONE3000")
                    fetchUser()
                    searchTones()
                }
                pickedToneId?.let { openPickedTone(it) }
            } catch (e: Exception) {
                // Signed out, the screen shows the sign-in prompt, not _error.
                _toastMessage.emit("Sign-in failed: ${e.tone3000Message()}")
            } finally {
                _isLoading.value = false
            }
        }
    }

    private suspend fun openPickedTone(toneId: String) {
        try {
            val tone = withContext(Dispatchers.IO) {
                api.getTone(toneId, _selectedArchitecture.value.value)
            } ?: return
            _openTone.emit(tone)
        } catch (e: Exception) {
            _toastMessage.emit("Couldn't open the tone: ${e.tone3000Message()}")
        }
    }

    /** The format to lock TONE3000's catalog to: only a plugin slot's. */
    fun selectFlowFormat(): String? = _selectedPlatform.value?.value.takeIf { _formatLocked.value }

    fun logout() {
        tokenManager.clear()
        _isAuthenticated.value = false
        _user.value = null
        _tones.value = emptyList()
        _error.value = null
        _toastMessage.tryEmit("Logged out")
    }

    /** Search as the user types, once they pause: search is rate-limited. */
    fun onQueryChanged(query: String) = searchTones(query, debounceMs = 400)

    /** Start over from page 1; replaces any search or page load in flight. */
    fun searchTones(query: String = currentQuery, debounceMs: Long = 0) {
        currentQuery = query
        searchJob?.cancel()
        pageJob?.cancel()
        // Every TONE3000 endpoint needs a session; signed out, the screen
        // shows the sign-in prompt instead of a 401.
        if (!tokenManager.hasTokens()) return
        searchJob = viewModelScope.launch {
            delay(debounceMs)
            _isLoading.value = true
            _error.value = null
            try {
                val result = withContext(Dispatchers.IO) { fetchPage(1) }
                currentPage = result.page
                totalPages = result.totalPages
                _tones.value = result.tones
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _tones.value = emptyList()
                handleApiError(e, "Couldn't load tones")
            } finally {
                // A superseded search must not clear the next one's spinner.
                if (isActive) _isLoading.value = false
            }
        }
    }

    fun loadNextPage() {
        if (_isLoading.value || currentPage >= totalPages || !tokenManager.hasTokens()) return
        pageJob = viewModelScope.launch {
            _isLoading.value = true
            try {
                val result = withContext(Dispatchers.IO) { fetchPage(currentPage + 1) }
                currentPage = result.page
                totalPages = result.totalPages
                // Results can shift between pages; don't list a tone twice.
                val shown = _tones.value.mapTo(HashSet()) { it.id }
                _tones.value = _tones.value + result.tones.filter { it.id !in shown }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleApiError(e, "Couldn't load more tones")
            } finally {
                if (isActive) _isLoading.value = false
            }
        }
    }

    /** Tones from [page] on, and the page they ended at. */
    private class PageResult(val tones: List<Tone>, val page: Int, val totalPages: Int)

    private fun fetchPage(page: Int): PageResult {
        val list = _tab.value.path
        if (list == null) {
            val result = api.searchTones(
                query = currentQuery,
                page = page,
                pageSize = SEARCH_PAGE_SIZE,
                gear = _selectedGear.value,
                tags = _selectedTags.value.joinToString("_").ifEmpty { null },
                sizes = _selectedSizes.value.joinToString("_").ifEmpty { null },
                format = _selectedPlatform.value?.value,
                architecture = _selectedArchitecture.value.value,
                calibrated = _calibratedOnly.value,
                verified = _verifiedOnly.value,
                sort = _selectedSort.value?.value
            ) ?: throw IOException("Empty search response")
            return PageResult(result.data, page, result.total_pages)
        }
        // The user's lists can't filter by format, so filter here, reading on
        // while a page has nothing in the format the plugin slot needs.
        // Downloaded is the account's history, from every device: list the
        // tones that still have files on this one.
        val format = _selectedPlatform.value?.value
        val onDeviceOnly = _tab.value == ToneTab.DOWNLOADED
        val filesDir = getApplication<Application>().filesDir
        var current = page
        while (true) {
            val result = api.getLibrary(list, current, LIBRARY_PAGE_SIZE, _selectedGear.value, currentQuery)
            val tones = result.data.filter {
                (format == null || it.formatValue().equals(format, ignoreCase = true)) &&
                    (!onDeviceOnly || ToneFileUtils.isToneOnDevice(filesDir, it))
            }
            if (tones.isNotEmpty() || current >= result.total_pages) {
                return PageResult(tones, current, result.total_pages)
            }
            current++
        }
    }

    private companion object {
        /** The most /tones/search returns per page. */
        const val SEARCH_PAGE_SIZE = 25
        /** The user's lists allow up to 100. */
        const val LIBRARY_PAGE_SIZE = 50
    }
}
