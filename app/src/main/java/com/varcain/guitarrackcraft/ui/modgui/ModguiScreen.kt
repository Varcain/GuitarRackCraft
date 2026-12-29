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

package com.varcain.guitarrackcraft.ui.modgui

import android.annotation.SuppressLint
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewAssetLoader
import android.app.Activity
import android.content.pm.ActivityInfo
import com.varcain.guitarrackcraft.engine.PluginInfo
import com.varcain.guitarrackcraft.engine.RackManager
import java.io.File

/**
 * JavaScript bridge for modgui: the host exposes setParameter(symbol, value) and getParameter(symbol).
 */
class ModguiHostBridge(
    @Volatile var pluginIndex: Int,
    pluginInfo: PluginInfo
) {
    private val symbolToIndex: Map<String, Int> = pluginInfo.ports
        .filter { it.isControl && !it.isAudio }
        .associate { it.symbol to it.index }

    @JavascriptInterface
    fun setParameter(symbol: String, value: Float) {
        symbolToIndex[symbol]?.let { portIndex ->
            RackManager.setParameter(pluginIndex, portIndex, value)
        }
    }

    @JavascriptInterface
    fun getParameter(symbol: String): Float {
        return symbolToIndex[symbol]?.let { portIndex ->
            RackManager.getParameter(pluginIndex, portIndex)
        } ?: 0f
    }

    var onContentSize: ((Int, Int) -> Unit)? = null
        internal set
    var onFilePickerRequested: (() -> Unit)? = null
        internal set
    var onModelSelected: ((String) -> Unit)? = null
        internal set
    var webView: WebView? = null
        internal set
    @Volatile
    var currentModelDisplayName: String? = null
        internal set
    @Volatile
    var currentModelFilesJson: String? = null
        internal set
    @Volatile
    var pageLoaded: Boolean = false
        internal set

    @JavascriptInterface
    fun setContentSize(width: Int, height: Int) {
        onContentSize?.invoke(width, height)
    }

    /** Set from JS thread, read from UI thread touch listener — volatile for cross-thread visibility. */
    @Volatile
    var isKnobDragging = false

    @JavascriptInterface
    fun setKnobActive(active: Boolean) {
        isKnobDragging = active
        webView?.post {
            webView?.parent?.requestDisallowInterceptTouchEvent(active)
        }
    }

    @JavascriptInterface
    fun requestFilePicker() {
        webView?.post {
            onFilePickerRequested?.invoke()
        }
    }

    @JavascriptInterface
    fun selectModelPath(path: String) {
        webView?.post {
            onModelSelected?.invoke(path)
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun ModguiScreen(
    pluginIndex: Int,
    contentWidth: Int = 0,
    contentHeight: Int = 0,
    onNavigateBack: () -> Unit
) {
    val context = LocalContext.current
    val pluginInfo = remember(pluginIndex) { RackManager.getRackPluginInfo(pluginIndex) }

    // Landscape orientation for wide plugins
    val activity = context as? Activity
    LaunchedEffect(contentWidth, contentHeight) {
        if (contentWidth > 0 && contentHeight > 0 && contentWidth > contentHeight * 1.3) {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE
        }
    }
    DisposableEffect(Unit) {
        onDispose { activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
    }

    if (pluginInfo == null || !pluginInfo.hasModgui) {
        Box(modifier = Modifier.fillMaxSize()) {
            Text(
                text = if (pluginInfo == null) "Plugin not found" else "No modgui UI for this plugin",
                modifier = Modifier.padding(16.dp)
            )
        }
        return
    }

    val basePath = pluginInfo.modguiBasePath
    val iconTemplate = pluginInfo.modguiIconTemplate
    val baseDir = File(basePath)
    val templateData = remember(basePath, pluginInfo) {
        parseModguiTtlAndPluginInfo(basePath, pluginInfo)
    }
    val assetLoader = remember(context, basePath, iconTemplate, templateData) {
        buildAssetLoader(context, baseDir, iconTemplate, templateData, pluginInfo, inline = false)
    }
    val loadUrl = "https://modgui.app/$iconTemplate"

    val bridge = remember {
        ModguiHostBridge(pluginIndex, pluginInfo)
    }
    bridge.pluginIndex = pluginIndex  // keep current after reorders
    LaunchedEffect(pluginIndex, templateData.pathParameters) {
        val pathUri = templateData.pathParameters.firstOrNull()?.uri ?: return@LaunchedEffect
        val path = RackManager.getPluginFilePath(pluginIndex, pathUri)
        if (!path.isNullOrEmpty()) {
            val displayName = if (path == "default") "Default" else File(path).nameWithoutExtension
            bridge.currentModelDisplayName = displayName
            if (bridge.pageLoaded) {
                pushModelDisplayToWebView(bridge.webView, displayName)
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AndroidView(
            factory = {
                buildModguiWebView(context, assetLoader, bridge, loadUrl).apply {
                    setScrollBarStyle(WebView.SCROLLBARS_OUTSIDE_OVERLAY)
                    clipChildren = false
                    clipToPadding = false
                    isFocusable = true
                }
            },
            modifier = Modifier.fillMaxSize()
        )
        // Floating back button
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
    }
}

/**
 * Inline modgui WebView composable for embedding in the rack. Scaled to fit screen width.
 * The WebView renders at the content's natural CSS pixel size, then WebView's built-in
 * overview mode scales it to fit the view width. Height is set proportionally.
 */
@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
fun InlineModguiView(
    pluginIndex: Int,
    pluginInfo: PluginInfo,
    isVisible: Boolean = true,
    modifier: Modifier = Modifier,
    onContentSize: ((Int, Int) -> Unit)? = null,
    onFilePickerRequested: (() -> Unit)? = null,
    modelDisplayName: String? = null,
    modelFiles: List<File> = emptyList(),
    onModelSelected: ((String) -> Unit)? = null
) {
    val context = LocalContext.current
    val basePath = pluginInfo.modguiBasePath
    val iconTemplate = pluginInfo.modguiIconTemplate
    val baseDir = File(basePath)
    val templateData = remember(basePath, pluginInfo) {
        parseModguiTtlAndPluginInfo(basePath, pluginInfo)
    }
    val assetLoader = remember(context, basePath, iconTemplate, templateData) {
        buildAssetLoader(context, baseDir, iconTemplate, templateData, pluginInfo, inline = true)
    }
    val loadUrl = "https://modgui.app/$iconTemplate"
    val bridge = remember {
        ModguiHostBridge(pluginIndex, pluginInfo)
    }
    bridge.pluginIndex = pluginIndex  // keep current after reorders
    LaunchedEffect(pluginIndex, templateData.pathParameters) {
        val pathUri = templateData.pathParameters.firstOrNull()?.uri ?: return@LaunchedEffect
        val path = RackManager.getPluginFilePath(pluginIndex, pathUri)
        if (!path.isNullOrEmpty()) {
            val displayName = if (path == "default") "Default" else File(path).nameWithoutExtension
            bridge.currentModelDisplayName = displayName
            if (bridge.pageLoaded) {
                pushModelDisplayToWebView(bridge.webView, displayName)
            }
        }
    }

    // Content natural size in CSS pixels, reported by JS after load
    var contentWidth by remember { mutableStateOf(0) }
    var contentHeight by remember { mutableStateOf(0) }

    bridge.onContentSize = { w, h ->
        contentWidth = w
        contentHeight = h
        onContentSize?.invoke(w, h)
    }
    bridge.onFilePickerRequested = onFilePickerRequested
    bridge.onModelSelected = onModelSelected

    // Push model display name into the modgui WebView when it changes (and cache
    // on bridge so onPageFinished applies it once the delayed WebView finishes loading).
    LaunchedEffect(modelDisplayName) {
        bridge.currentModelDisplayName = modelDisplayName
        if (modelDisplayName != null && bridge.pageLoaded) {
            pushModelDisplayToWebView(bridge.webView, modelDisplayName)
        }
    }

    // Push model file list into the modgui WebView when it changes
    LaunchedEffect(modelFiles) {
        if (modelFiles.isNotEmpty()) {
            val json = modelFiles.joinToString(",", "[", "]") { f ->
                val name = f.nameWithoutExtension.replace("\\", "\\\\").replace("\"", "\\\"")
                val path = f.absolutePath.replace("\\", "\\\\").replace("\"", "\\\"")
                """{"name":"$name","path":"$path"}"""
            }
            bridge.currentModelFilesJson = json
            if (bridge.pageLoaded) {
                pushModelFilesToWebView(bridge.webView, json)
            }
        }
    }

    // Delay WebView creation to avoid race with X11/EGL teardown.
    // WebView initialization triggers EGL driver cleanup that can destroy
    // mutexes shared with HWUI threads, causing "pthread_mutex_lock on
    // destroyed mutex" crash when switching from X11 to MODGUI.
    var isWebViewReady by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(1000) // 1 second delay for X11 cleanup to complete
        isWebViewReady = true
    }

    // Periodically refresh modgui port visuals from native values so changes
    // made via X11 UI or sliders are reflected in the modgui knobs/toggles.
    // Only runs when visible to save CPU when scrolled off-screen.
    LaunchedEffect(bridge, isVisible) {
        if (!isVisible) return@LaunchedEffect
        while (true) {
            delay(200) // 5Hz refresh rate
            bridge.webView?.post {
                bridge.webView?.evaluateJavascript(
                    "if(typeof _modRefreshPorts==='function')_modRefreshPorts();", null
                )
            }
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val containerWidthPx = constraints.maxWidth
        val containerHeightPx = constraints.maxHeight

        if (!isWebViewReady) {
            // Show placeholder while waiting for X11 cleanup
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator()
            }
            return@BoxWithConstraints
        }

        AndroidView(
            factory = {
                buildModguiWebView(context, assetLoader, bridge, loadUrl).also {
                    bridge.webView = it
                }
            },
            update = { webView ->
                // Scale content to fill container
                if (contentWidth > 0 && contentHeight > 0) {
                    webView.evaluateJavascript(
                        "if (typeof scaleToFill === 'function') scaleToFill($containerWidthPx, $containerHeightPx);",
                        null
                    )
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight()
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun buildModguiWebView(
    context: android.content.Context,
    assetLoader: WebViewAssetLoader,
    bridge: ModguiHostBridge,
    loadUrl: String
): WebView {
    return WebView(context).apply {
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
        settings.javaScriptEnabled = true
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = false
        settings.apply {
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
        }
        overScrollMode = WebView.OVER_SCROLL_NEVER
        isVerticalScrollBarEnabled = false
        isHorizontalScrollBarEnabled = false
        isScrollContainer = false
        // Touch handling: give JS a grace period to signal knob interaction
        // via setKnobActive(true) before deciding to release to parent scroll.
        var downTime = 0L
        var decided = false
        val gracePeriodMs = 150L
        setOnTouchListener { v, event ->
            when (event.action) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    downTime = android.os.SystemClock.uptimeMillis()
                    decided = false
                    bridge.isKnobDragging = false
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    if (!decided) {
                        val elapsed = android.os.SystemClock.uptimeMillis() - downTime
                        if (bridge.isKnobDragging) {
                            // JS claimed the touch — keep it
                            decided = true
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                        } else if (elapsed > gracePeriodMs) {
                            // Grace period expired, JS didn't claim — release to parent
                            decided = true
                            v.parent?.requestDisallowInterceptTouchEvent(false)
                        }
                        // During grace period: don't decide yet, keep touch
                    }
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    decided = false
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
            false // Don't consume — let WebView handle the event for JS
        }
        webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val url = request?.url ?: return null
                return assetLoader.shouldInterceptRequest(url) ?: super.shouldInterceptRequest(view, request)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                bridge.pageLoaded = true
                bridge.currentModelFilesJson?.let { pushModelFilesToWebView(view, it) }
                bridge.currentModelDisplayName?.let { pushModelDisplayToWebView(view, it) }
            }
        }
        addJavascriptInterface(bridge, "AndroidHost")
        this.loadUrl(loadUrl)
    }
}

private fun pushModelDisplayToWebView(webView: WebView?, displayName: String) {
    val escaped = displayName.replace("\\", "\\\\").replace("'", "\\'")
    webView?.post {
        webView.evaluateJavascript(
            "if(typeof _modSetPathDisplay==='function')_modSetPathDisplay('$escaped');",
            null
        )
    }
}

private fun pushModelFilesToWebView(webView: WebView?, filesJson: String) {
    val escaped = filesJson.replace("'", "\\'")
    webView?.post {
        webView.evaluateJavascript(
            "if(typeof _modSetModelList==='function')_modSetModelList('$escaped');",
            null
        )
    }
}

private fun buildAssetLoader(
    context: android.content.Context,
    baseDir: File,
    iconTemplate: String,
    templateData: ModguiTemplateData,
    pluginInfo: PluginInfo,
    inline: Boolean = false
): WebViewAssetLoader {
    return WebViewAssetLoader.Builder()
        .setDomain("modgui.app")
        .addPathHandler("/") { path ->
            val relativePath = path.trimStart('/')
            if (relativePath.startsWith("resources/")) {
                // Try plugin bundle first: map /resources/X → modgui/X
                // Plugins like GxBlueAmp bundle their own specific images
                // (background, knobs, switches) that must take priority over
                // the generic shared resources.
                val resourceFileName = relativePath.removePrefix("resources/")
                val bundleResourceFile = File(baseDir, "modgui/$resourceFileName")
                if (bundleResourceFile.exists() &&
                    bundleResourceFile.canonicalPath.startsWith(baseDir.canonicalPath)) {
                    val ext = bundleResourceFile.extension.lowercase()
                    val mimeType = when (ext) {
                        "png" -> "image/png"
                        "jpg", "jpeg" -> "image/jpeg"
                        "gif" -> "image/gif"
                        "webp" -> "image/webp"
                        "svg" -> "image/svg+xml"
                        "css" -> "text/css"
                        else -> "application/octet-stream"
                    }
                    return@addPathHandler WebResourceResponse(mimeType, "UTF-8",
                        bundleResourceFile.inputStream())
                }
                // Fall back to shared modgui resources (boxy pedal themes, etc.)
                val assetPath = "lv2/modgui_shared_resources/$relativePath"
                val sharedResult = try {
                    val bytes = context.assets.open(assetPath).use { it.readBytes() }
                    val ext = assetPath.substringAfterLast('.', "").lowercase()
                    val mimeType = when (ext) {
                        "png" -> "image/png"
                        "jpg", "jpeg" -> "image/jpeg"
                        "gif" -> "image/gif"
                        "webp" -> "image/webp"
                        "svg" -> "image/svg+xml"
                        "css" -> "text/css"
                        else -> "application/octet-stream"
                    }
                    WebResourceResponse(mimeType, "UTF-8", bytes.inputStream())
                } catch (_: Exception) {
                    null
                }
                if (sharedResult != null) return@addPathHandler sharedResult
            }
            val file = File(baseDir, relativePath)
            if (!file.exists()) return@addPathHandler null
            if (!file.canonicalPath.startsWith(baseDir.canonicalPath)) return@addPathHandler null
            val isIconTemplate = relativePath == iconTemplate
            val mimeType = when (file.extension.lowercase()) {
                "html", "htm" -> "text/html"
                "css" -> "text/css"
                "js" -> "application/javascript"
                "png" -> "image/png"
                "jpg", "jpeg" -> "image/jpeg"
                "gif" -> "image/gif"
                "webp" -> "image/webp"
                "svg" -> "image/svg+xml"
                else -> "application/octet-stream"
            }
            val inputStream = when {
                isIconTemplate && (file.extension == "html" || file.extension == "htm") -> {
                    val raw = file.readText(Charsets.UTF_8)
                    val fragment = renderModguiTemplate(raw, templateData)
                    val cssName = iconTemplate.replace(Regex("""^.*/icon-(.+)\.html?$"""), "stylesheet-$1.css")
                    val portsJson = buildPortsJson(pluginInfo)
                    val scaleStyle = if (inline) {
                        """
                        <style>
                        html, body { margin: 0; padding: 0; background: transparent; overflow: hidden; touch-action: none; }
                        .mod-pedal-input, .mod-pedal-output { display: none !important; }
                        .modgui-inline-wrap {
                            position: absolute; top: 0; left: 0;
                            transform-origin: top left;
                            overflow: visible;
                        }
                        ::-webkit-scrollbar { display: none; }
                        </style>
                        <script>
                        var _naturalW = 0, _naturalH = 0;
                        window.addEventListener('load', function() {
                            requestAnimationFrame(function() {
                            var wrap = document.querySelector('.modgui-inline-wrap');
                            if (!wrap) return;
                            // Measure at no transform
                            wrap.style.transform = 'none';
                            var cw = 0, ch = 0;
                            // Prefer the mod-pedal element's explicit CSS dimensions
                            var pedal = wrap.querySelector('[class*="mod-pedal"]');
                            if (pedal && pedal.offsetWidth > 0 && pedal.offsetHeight > 0) {
                                cw = pedal.offsetWidth;
                                ch = pedal.offsetHeight;
                            } else {
                                // Fallback: measure all descendants
                                cw = wrap.scrollWidth;
                                ch = wrap.scrollHeight;
                                var base = wrap.getBoundingClientRect();
                                var children = wrap.querySelectorAll('*');
                                for (var i = 0; i < children.length; i++) {
                                    var cr = children[i].getBoundingClientRect();
                                    if (cr.width === 0 && cr.height === 0) continue;
                                    cw = Math.max(cw, cr.right - base.left);
                                    ch = Math.max(ch, cr.bottom - base.top);
                                }
                            }
                            _naturalW = cw;
                            _naturalH = ch;
                            if (cw > 0 && ch > 0) {
                                AndroidHost.setContentSize(Math.ceil(cw), Math.ceil(ch));
                                fitInline();
                            }
                            });
                        });

                        function fitInline() {
                            if (_naturalW === 0 || _naturalH === 0) return;
                            var wrap = document.querySelector('.modgui-inline-wrap');
                            if (!wrap) return;
                            var vw = document.documentElement.clientWidth;
                            var vh = document.documentElement.clientHeight;
                            var scale = Math.min(vw / _naturalW, vh / _naturalH);
                            var scaledW = _naturalW * scale;
                            var scaledH = _naturalH * scale;
                            var offsetX = (vw - scaledW) / 2;
                            var offsetY = (vh - scaledH) / 2;
                            wrap.style.transform = 'translate(' + offsetX + 'px, ' + offsetY + 'px) scale(' + scale + ')';
                        }

                        // Called from Android when container size changes
                        function scaleToFill() { fitInline(); }

                        window.addEventListener('resize', fitInline);
                        </script>
                        """
                    } else ""
                    val fullscreenWrapper = if (!inline) """
                        <style>
                        html, body { overflow: hidden; touch-action: none; margin: 0; padding: 0;
                            width: 100vw; height: 100vh; background: transparent; }
                        .modgui-center-wrap {
                            position: absolute; top: 0; left: 0;
                            transform-origin: top left;
                            overflow: visible;
                        }
                        ::-webkit-scrollbar { display: none; }
                        </style>
                        <script>
                        window.addEventListener('load', function() {
                            var wrap = document.querySelector('.modgui-center-wrap');
                            var el = wrap.firstElementChild;
                            if (!el) return;
                            var naturalW = 0, naturalH = 0;
                            function measure() {
                                wrap.style.transform = 'none';
                                var cw = 0, ch = 0;
                                // Prefer the mod-pedal element's explicit CSS dimensions
                                var pedal = wrap.querySelector('[class*="mod-pedal"]');
                                if (pedal && pedal.offsetWidth > 0 && pedal.offsetHeight > 0) {
                                    cw = pedal.offsetWidth;
                                    ch = pedal.offsetHeight;
                                } else {
                                    // Fallback: measure all descendants
                                    cw = wrap.scrollWidth;
                                    ch = wrap.scrollHeight;
                                    var base = wrap.getBoundingClientRect();
                                    var children = wrap.querySelectorAll('*');
                                    for (var i = 0; i < children.length; i++) {
                                        var cr = children[i].getBoundingClientRect();
                                        if (cr.width === 0 && cr.height === 0) continue;
                                        cw = Math.max(cw, cr.right - base.left);
                                        ch = Math.max(ch, cr.bottom - base.top);
                                    }
                                }
                                naturalW = cw;
                                naturalH = ch;
                                document.title = 'content=' + cw + 'x' + ch;
                            }
                            function fit() {
                                if (naturalW === 0) measure();
                                if (naturalW === 0 || naturalH === 0) return;
                                var vw = document.documentElement.clientWidth;
                                var vh = document.documentElement.clientHeight;
                                var scale = Math.min(vw / naturalW, vh / naturalH) * 0.85;
                                var scaledW = naturalW * scale;
                                var scaledH = naturalH * scale;
                                var offsetX = (vw - scaledW) / 2;
                                var offsetY = (vh - scaledH) / 2;
                                wrap.style.transform = 'translate(' + offsetX + 'px, ' + offsetY + 'px) scale(' + scale + ')';
                                document.title = 'content=' + naturalW + 'x' + naturalH + ' vp=' + vw + 'x' + vh + ' scale=' + scale.toFixed(3);
                            }
                            measure();
                            fit();
                            window.addEventListener('resize', function() {
                                fit();
                            });
                        });
                        </script>
                        <div class="modgui-center-wrap">
                        $fragment
                        </div>
                    """ else """<div class="modgui-inline-wrap">$fragment</div>"""
                    val viewportMeta = """<meta name="viewport" content="width=1200, initial-scale=1, user-scalable=no">"""
                    val bodyStyle = if (inline) {
                        """style="margin:0; padding:0; background:transparent;" """
                    } else ""
                    val fullHtml = """
                        <!DOCTYPE html>
                        <html>
                        <head>
                        <meta charset="UTF-8">
                        $viewportMeta
                        <link rel="stylesheet" href="$cssName">
                        <style>
                        /* Disable Android WebView tap highlight and text selection */
                        * { -webkit-tap-highlight-color: transparent; -webkit-user-select: none; user-select: none; }
                        /* Base MOD platform styles (from mod-ui pedals.css + bootstrap) */
                        .clearfix:before, .clearfix:after { display: table; content: " "; }
                        .clearfix:after { clear: both; }
                        .mod-pedal { display: inline-block; z-index: 100; }
                        .mod-pedal .mod-drag-handle { position: absolute; top: 0; left: 0; right: 0; bottom: 0; z-index: 20; pointer-events: none; }
                        .mod-pedal .mod-pedal-input { position: absolute; top: 106px; left: -88px; width: 88px; }
                        .mod-pedal .mod-pedal-output { position: absolute; top: 106px; right: -87px; width: 87px; }
                        .mod-pedal .mod-control-group { z-index: 20; }
                        .mod-knob { overflow: visible !important; }
                        /* Bypass indicator light — CSS-only, no external PNG required */
                        .mod-pedal .mod-light { display: flex; align-items: center; justify-content: center; }
                        .mod-pedal .mod-light::after { content: ''; width: 14px; height: 14px; border-radius: 50%; display: block; }
                        .mod-pedal .mod-light.on::after  { background: radial-gradient(circle at 35% 35%, #ff6060, #cc0000); box-shadow: 0 0 6px 2px rgba(200,0,0,0.7); }
                        .mod-pedal .mod-light.off::after { background: radial-gradient(circle at 35% 35%, #552222, #331111); }
                        /* Lift Amp X titles clear of the pointer without moving the knob strip. */
                        .mod-rack-model-001 .mod-chicken-head { margin-top: -6px; padding-top: 6px; }
                        .mod-rack-model-001 .mod-chicken-head .mod-chicken-head-title {
                            z-index: 2; pointer-events: none; text-shadow: 0 1px 2px black;
                        }
                        /* Keep the selector and its open list inside NAM's fixed 560 x 268 panel. */
                        .mod-pedal-nam .group2 {
                            position: absolute; display: block; top: auto; bottom: 25px; width: 409px; z-index: 31;
                        }
                        .mod-pedal-nam .group2 .mod-enumerated-group { display: block; }
                        .mod-pedal-nam .mod-enumerated .mod-enumerated-list {
                            bottom: 100%; max-height: 200px; touch-action: pan-y; overscroll-behavior: contain;
                        }
                        .mod-pedal-nam .mod-enumerated-list > div { overflow-wrap: anywhere; }
                        /* The NAM bypass stylesheet reverses the switch images for an enabled effect. */
                        .mod-pedal-nam .nam-quality.on { background-image: url(/resources/bypass_on.png); }
                        .mod-pedal-nam .nam-quality.off { background-image: url(/resources/bypass_off.png); }
                        .nam-quality::before, .nam-quality::after {
                            position: absolute; white-space: nowrap; color: white; font: bold 16px/47px sans-serif;
                        }
                        .nam-quality::before { content: "A2 Lite"; right: 100%; }
                        .nam-quality::after { content: "Full"; left: 100%; }
                        </style>
                        $scaleStyle
                        </head>
                        <body $bodyStyle>
                        $fullscreenWrapper
                        <script>
                        ${modguiRuntimeJs(context, portsJson)}
                        </script>
                        </body>
                        </html>
                    """.trimIndent()
                    fullHtml.toByteArray(Charsets.UTF_8).inputStream()
                }
                file.extension.lowercase() == "css" -> {
                    var css = file.readText(Charsets.UTF_8)
                    css = css.replace("{{{cns}}}", "")
                    css = css.replace("{{{ns}}}", "")
                    css = Regex("""@import\s+url\s*\(\s*[^)]*fonts[^)]*\)\s*;?\s*""").replace(css, "/* fonts not in bundle */\n")
                    css.toByteArray(Charsets.UTF_8).inputStream()
                }
                else -> file.inputStream()
            }
            WebResourceResponse(mimeType, "UTF-8", inputStream)
        }
        .build()
}

private fun buildPortsJson(pluginInfo: PluginInfo): String {
    val entries = pluginInfo.controlPorts.joinToString(",") { p ->
        val sp = if (p.scalePoints.isNotEmpty()) {
            p.scalePoints.joinToString(",", "[", "]") { s ->
                """{"label":"${s.label.replace("\"", "\\\"")}","value":${s.value}}"""
            }
        } else "[]"
        val footswitch = if (pluginInfo.id == "http://github.com/mikeoliphant/neural-amp-modeler-lv2" &&
            p.symbol == "quality_scale"
        ) ""","namQuality":true""" else ""
        """{"symbol":"${p.symbol.replace("\"", "\\\"")}","min":${p.minValue},"max":${p.maxValue},"default":${p.defaultValue},"toggle":${p.isToggle},"scalePoints":$sp$footswitch}"""
    }
    return "[$entries]"
}

/** Cache for modgui_runtime.js template loaded from assets. */
private var modguiRuntimeJsTemplate: String? = null

private fun modguiRuntimeJs(context: android.content.Context, portsJson: String): String {
    val template = modguiRuntimeJsTemplate ?: run {
        context.assets.open("modgui_runtime.js").bufferedReader().use { it.readText() }
            .also { modguiRuntimeJsTemplate = it }
    }
    return template.replace("\$PORTS_JSON", portsJson)
}
