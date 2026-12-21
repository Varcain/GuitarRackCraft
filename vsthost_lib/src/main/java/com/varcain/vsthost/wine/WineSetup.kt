package com.varcain.vsthost.wine

import android.content.Context
import android.system.ErrnoException
import android.system.Os
import android.util.Log
import com.varcain.vsthost.util.deleteTreeNoFollow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.util.zip.GZIPInputStream

/**
 * First-run setup for the fex-pivot wine chain.
 *
 *  Layout on device (no proot, no chroot, no box64):
 *
 *    <files_dir>/wine/                  wine install root (chroot-style paths)
 *      bin/{wine,wineserver}                           ELF symlinks → nativeLibraryDir/lib*.so
 *      lib/wine/aarch64-unix/<name>.so                 ELF symlinks → nativeLibraryDir/lib*.so
 *      lib/wine/{aarch64,i386}-windows/<name>.dll      PE files (see below)
 *      lib/wine/aarch64-windows/libarm64ecfex.dll      FEX PE files
 *      lib/wine/aarch64-windows/libwow64fex.dll
 *
 *    <files_dir>/wineprefix/            user prefix (wineboot populates on first run)
 *      drive_c/...
 *      dosdevices/c: -> ../drive_c
 *      dosdevices/z: -> /
 *      drive_c/windows/winsxs/manifests/...            Common-Controls 6 SxS
 *
 *  The ELF side (loader, wineserver, unix libs) ships as lib*.so in
 *  nativeLibraryDir and is symlinked to the fixed paths wine expects. The PE
 *  side depends on the manifest schema (see [WineRuntimeManifest]): legacy
 *  schema 1 disguised every PE file as a libwine_NNNN.so and symlinked it
 *  the same way; schema 2 ships them under their real names in APK assets
 *  and [WineAssetInstaller] extracts them as read-only regular files — the
 *  full flavor's targetSdk 28 SELinux domain allows execute + execmod on
 *  app_data_file, so wine can map and relocate them from filesDir.
 *
 *  Master branch's WineSetup.kt was much heavier — it had to handle a proot
 *  chroot, box64's PT_INTERP paradox, and a Winlator rootfs tarball. None
 *  of that applies here: arm64 wine runs natively under Bionic.
 */
object WineSetup {
    private const val TAG = "WineSetup"

    /** Bump when the manifest schema changes so the install is rebuilt.
     *  v3: wine 10.10 → 11.9 bump (different DLL set + manifest; forces a
     *  full re-extract + symlink rebuild on the device).
     *  v4: 11.9 rebuilt with patch 0014 (renamed-ntdll loader bridge) +
     *  re-packed (libwine_NNNN.so numbering may differ) — force re-extract.
     *  v5: 0014 extended with server/unicode.c WINEDATADIR override
     *  (wineserver l_intl.nls) — rebuilt + re-packed.
     *  v6: patch 0015 (ntdll/sync RtlWaitOnAddress drain) — fixes
     *  vst3_host ARM64EC init deadlock; rebuilt + re-packed.
     *  v7: patch 0016 (combase NULL-stub fallback) — AmpliTube component
     *  creation COM-marshal fix; rebuilt + re-packed.
     *  v8: patch 0017 (win32u NtUserSetFocus cross-thread attach) —
     *  editor focus; rebuilt + re-packed.
     *  v9: vstpoc-cwx instrumentation in win32u NtUserCreateWindowEx
     *  (diagnose editor-thread cross-thread alert-wait deadlock on 11.9);
     *  win32u.so rebuilt + re-packed. TEMPORARY — revert after diagnosis.
     *  v10: vstpoc-cwx sub-markers inside get_window_surface (block is there;
     *  pinpoint which internal call: pWindowPosChanging / surface). TEMP.
     *  v11: vstpoc-cwx2 markers in winex11 create_win_data/create_whole_window
     *  (block confirmed in pWindowPosChanging→create_win_data). TEMP.
     *  v12: cwx2 unconditional + create_win_data ENTER marker (v11 size gate
     *  hid markers; disambiguate dispatch vs get_win_data vs create). TEMP. */
    // v40: patch 0062 — comdlg32 GetOpenFileName/IFileOpenDialog routes Wine file picks through Android SAF.
    private const val SETUP_VERSION = 40  // v39: patch 0061 — kernelbase WaitForSingleObjectEx/WaitForMultipleObjectsEx sent-msg drain on the JUCE WaitableEvent (kernel-object) wait, the TH-U deadlock fix; bump to re-extract the rebuilt kernelbase.dll. // v38: DXVK/D3D11 plugin editors (AmpliTube, Ampbox) now RENDER on software lavapipe. Two lavapipe-build roots, both ours: (1) lavapipe was built with empty -Dplatforms so LVP_USE_WSI_PLATFORM was undefined → lvp_device.c dropped VK_KHR_swapchain from its tables → DXVK couldn't create the D3D11 device. Fix = -DLVP_USE_WSI_PLATFORM in build-lavapipe-android.sh (the headless sw WSI was already compiled). (2) llvmpipe's DETECT_OS_LINUX device-memory path (forced by MESA_FORCE_LINUX) backs allocations with a shared memfd + mmap(MAP_SHARED), which Android untrusted_app seccomp blocks → map_memory returned MAP_FAILED → vkMapMemory handed DXVK -1 → c0000005. Fix = patches/mesa/0004 gates the memfd path behind !defined(MESA_FORCE_LINUX) → plain malloc on Android. Plus vulkan-loader/0001 now also enumerates VK_KHR_swapchain (device) and win32u 0059 forces has_VK_KHR_swapchain under VSTPOC_FORCE_LAVAPIPE. Run with MESA_VK_WSI_HEADLESS_SWAPCHAIN=1. bump so installs re-extract the rebuilt lavapipe + loader. // v37: turnip-libs.tar.gz Khronos loader (libvulkan.so.1) patched to ENUMERATE VK_KHR_surface (vulkan-loader/0001). Built software-only (all platform WSI off), the loader advertised no surface extensions and lavapipe (empty platforms) only enumerates VK_EXT_headless_surface, so DXVK's required VK_KHR_surface was absent → D3D11/DXVK editors (AmpCraft, Ampbox) crashed on a NULL instance on lavapipe. With the loader advertising VK_KHR_surface (it always implements the trampolines) + win32u patch 0059 rewriting the host surface to VK_EXT_headless_surface, DXVK editors now render on lavapipe. bump so installs re-extract the patched loader. // v36: lavapipe (Mesa software Vulkan, libvulkan_lvp.so + lvp_icd.aarch64.json) added to turnip-libs.tar.gz, and the mesa-zink shim (vulkan_turnip_shim) gained a lavapipe final fallback + VSTPOC_FORCE_LAVAPIPE gate. The universal software-Vulkan floor: when no GPU Vulkan can run zink/DXVK (non-Adreno, or a vendor Vulkan lacking robustness2/nullDescriptor), the editor still renders (slow but correct). bump so installs re-extract both new assets. // v35: mesa-zink-libs.tar.gz vulkan_turnip_shim now falls back to the system Vulkan (adrenotools no-driver, then /system/lib64/libvulkan.so) when Turnip/adrenotools is unavailable — so zink/the GL editor isn't Adreno-locked. bump so installs re-extract the new shim. // v34: turnip-libs.tar.gz AdrenoTools HAL Turnip (vulkan.ad07xx.so, exports HMI) is now BUILT FROM SOURCE (mesa 24.2.8 submodule, -Dplatforms=android -Dandroid-stub=true -Dplatform-sdk-version=34, kgsl) instead of the K11MCH1 Turnip_v26.0.0_R8.zip prebuilt — Phase 3 (final) of the prebuilt→source migration; the last prebuilt + last fetch-*.sh retired. structural match to R8 (HMI + identical DT_NEEDED). bump so existing installs re-extract
    // v33: turnip-libs.tar.gz Turnip ICD (libvulkan_freedreno.so) + libdrm.so are now BUILT FROM SOURCE (mesa 24.2.8 submodule, no-WSI -Dplatforms= + libdrm-2.4.125) instead of Termux .debs — Phase 2 of the prebuilt→source migration; the entire Termux WSI cluster (libxcb*/wayland/xshmfence/android-shmem/ffi/zstd/libz.so.1) is dropped. bump so existing installs re-extract the new asset
    // v32: turnip-libs.tar.gz's Khronos Vulkan loader (libvulkan.so.1) is now BUILT FROM SOURCE (external/Vulkan-Loader v1.3.296, CMAKE_SYSTEM_NAME=Linux generic discovery) instead of the Termux vulkan-loader-generic .deb — Phase 1 of the prebuilt→source migration; bump so existing installs re-extract the swapped loader
    // v31: turnip-libs.tar.gz now bundles the AdrenoTools HAL Turnip (vulkan.ad07xx.so, exports HMI) alongside the Khronos ICD — the HAL driver is the adrenotools/zink PRIMARY GPU path (kgsl) and was previously only device-pushed (lost on clean reinstall → AmpliTube black)
    // v30: repackaged mesa-zink-libs.tar.gz with the 6 zink fixes (kopper/swrast dri_target, EGL_OPENGL_API, zink-HW pdev, etc.) — the asset was stale (only device-pushed before); fixes "DRI_SWRast version 5" fatal after a data wipe

    data class Setup(
        val wineRoot: File,
        val winePrefix: File,
        val wineBinary: File,
        val wineServer: File,
        val wineDllPath: File,
        val nativeLibraryDir: File,
    )

    /** Written once this APK install's runtime files (ELF links, PE assets,
     *  NLS/Turnip/Mesa and VST hosts) are in place. It holds nativeLibraryDir,
     *  so a previous install's marker is never trusted. WineHostProcess waits
     *  for it before forking wine — keep the name in sync with
     *  WineHostProcess.cpp. */
    private const val READY_MARKER = ".vstpoc-ready"

    /** Runtime install state, for UI. [Extracting] only happens on the first
     *  launch after an install/update that changed the PE pack. */
    sealed interface RuntimeProgress {
        object Idle : RuntimeProgress
        data class Extracting(val done: Int, val total: Int) : RuntimeProgress
        object Ready : RuntimeProgress
    }

    private val _progress = MutableStateFlow<RuntimeProgress>(RuntimeProgress.Idle)
    val progress: StateFlow<RuntimeProgress> = _progress.asStateFlow()

    private val ensureLock = Any()

    /** Serialized: the app start-up path and the VST UI can both call this, and
     *  a runtime (re)install must not interleave with another. */
    fun ensure(ctx: Context): Setup = synchronized(ensureLock) { ensureLocked(ctx) }

    private fun ensureLocked(ctx: Context): Setup {
        val wineRoot = File(ctx.filesDir, "wine")
        val winePrefix = File(ctx.filesDir, "wineprefix")
        val nativeLibDir = File(ctx.applicationInfo.nativeLibraryDir)
        val versionFile = File(wineRoot, ".vstpoc-fex-version")

        // The version file stores SETUP_VERSION + nativeLibraryDir path.
        // Android randomizes the APK install path on every install, so symlinks
        // baked at extraction-time go stale. Refresh manifest symlinks every
        // launch (cheap); only rebuild the whole tree when SETUP_VERSION
        // changes.
        val expected = "$SETUP_VERSION\n${nativeLibDir.absolutePath}"
        val current = if (versionFile.exists()) versionFile.readText() else null
        val needFullRebuild = current == null ||
            current.lineSequence().firstOrNull()?.trim()?.toIntOrNull() != SETUP_VERSION

        if (needFullRebuild) {
            Log.i(TAG, "wine install full rebuild (have=$current, want=v$SETUP_VERSION)")
            wineRoot.deleteTreeNoFollow()
            wineRoot.mkdirs()
        }

        val t0 = System.currentTimeMillis()
        val readyMarker = File(wineRoot, READY_MARKER)
        Files.deleteIfExists(readyMarker.toPath())
        try {
            val manifest = WineRuntimeManifest.load(ctx)
            applyElfSymlinks(wineRoot, nativeLibDir, manifest)
            WineAssetInstaller.install(ctx, wineRoot, manifest) { done, total ->
                _progress.value = RuntimeProgress.Extracting(done, total)
            }
            if (needFullRebuild) {
                extractNlsTarball(ctx, wineRoot)
                extractTurnipLibs(ctx, wineRoot)
                extractMesaZinkLibs(ctx, wineRoot)
            }
            stageVstHosts(ctx)
            // Runtime files are complete: let native wine launches proceed. The
            // seeders below only touch prefixes, so a failing one can't block wine.
            val tmp = File(wineRoot, "$READY_MARKER.tmp")
            tmp.writeText(nativeLibDir.absolutePath)
            Os.rename(tmp.absolutePath, readyMarker.absolutePath)
            _progress.value = RuntimeProgress.Ready
        } finally {
            if (_progress.value is RuntimeProgress.Extracting) _progress.value = RuntimeProgress.Idle
        }
        // DO NOT extract wine.inf. Its DefaultInstall → RegisterDlls phase
        // spins forever under FEX (shell32's DllRegisterServer loops in COM
        // apartment init), and we need little of it: RegisterDlls mostly
        // registers media/IE/.NET COM classes our VST hosting never uses, and
        // IRemUnknown (the one cross-process proxy/stub
        // the iLok install needs) is NOT in wine.inf at all. We seed the few
        // real OLE/DCOM marshalers directly instead — see seedOleMarshalers().
        // The classes installers do use (ShellLink, script engines, …) go only
        // into installer/manager prefixes — see seedComRegistrations().
        // Keeping wine.inf out of share/wine also makes the lazy prefix-update
        // path a no-op, the behavior the working baseline relied on.
        File(wineRoot, "share/wine/wine.inf").delete()
        seedWinePrefix(winePrefix)
        seedSystem32(wineRoot, winePrefix)
        seedUserFolders(ctx, winePrefix)
        seedFonts(ctx, winePrefix)
        seedCommonControlsManifests(winePrefix)
        seedRpcSsService(winePrefix)
        seedCryptoProviders(winePrefix)
        seedCryptoProvidersFull(ctx, winePrefix)  // full CSP set incl. 32-bit (Wow6432Node) Enhanced RSA+AES — 32-bit installers' SHA256 CryptAcquireContext
        seedCryptoOids(ctx, winePrefix)  // Cryptography\OID function table (SHA256 catalog verify) for signature-checking installers
        seedWinTrust(ctx, winePrefix)    // wintrust trust providers + root certs (WinVerifyTrust on signed catalogs / drivers)
        seedComClasses(winePrefix)
        seedWicDecoders(winePrefix)    // WIC PNG/JPEG/etc. decoders → plugin skins decode (6505Red white editor)
        seedWicMetadataReaders(winePrefix)  // WIC PNG metadata chunk readers → plugins reading PNG metadata don't crash (6505Red)
        seedWicFactory(winePrefix)  // WICImagingFactory CLSID → plugins that CoCreateInstance it don't crash (The Anvil)
        seedWicPatterns(winePrefix)  // decoder magic-byte Patterns → CreateDecoderFromStream works (The Anvil amp art)
        seedWicPixelFormats(winePrefix)  // WIC pixel formats → IWICFormatConverter works → D2D draws decoded images (The Anvil)
        seedWow64ClassesLink(winePrefix)  // REG_LINK so 32-bit plugins can SEE the Wow6432Node\Classes seeds above
        seedWow64Emulator(winePrefix)  // wine 11.x: point ARM64EC/wow64 at FEX
        seedDisableCrashDialog(winePrefix)  // no winedbg popup on subprocess crashes
        seedOleMarshalers(ctx, winePrefix)  // ole32 PSFactory + OLE/DCOM interface proxy-stubs (IRemUnknown etc.) for cross-process COM (iLok install)
        seedFontReplacements(winePrefix)  // dwrite family aliases (CEF FontCache CHECK)
        /* Also seed every existing wineprefix_template_<id> dir (installer
         * mode plugins like X50II clone from their own template, not from
         * the base prefix — without this, the RpcSs registration only
         * helps IMPORTED .dll plugins, not INSTALLED ones). */
        winePrefix.parentFile?.listFiles { f ->
            f.isDirectory && f.name.startsWith("wineprefix_template_")
        }?.forEach { template ->
            seedRpcSsService(template)
        }
        /* Crypto providers must reach EVERY existing per-plugin prefix
         * (imported wineprefix_v, installer wineprefix_e, and templates) —
         * those were cloned from the base BEFORE this seed existed, so they'd
         * otherwise stay empty. Required for any plugin whose license check
         * calls CryptAcquireContext (e.g. AmpliTube 5's authorization thread).
         * Same for fonts: prefixes cloned before we shipped wine's real core
         * fonts (Tahoma/System/…) + the full-path DirectWrite registration
         * would lack them, so CEF/Chromium plugins (BIAS FX 2) would still hit
         * the SystemFonts recursion → black editor. seedFonts is idempotent
         * (skips existing files; marker-gated registry/substitute appends).
         * Same for user folders: prefixes cloned before this seed laid out the
         * C:\users\<user> profile would lack Documents/AppData/etc., so any
         * plugin generating first-run user data (BIAS FX 2's FX/preset catalog)
         * would silently fail. seedUserFolders is idempotent (mkdirs no-ops). */
        winePrefix.parentFile?.listFiles { f ->
            f.isDirectory && f.name.startsWith("wineprefix_")
        }?.forEach { p ->
            seedCryptoProviders(p); seedComClasses(p); seedWicDecoders(p); seedWicMetadataReaders(p); seedWicFactory(p); seedWicPatterns(p); seedWicPixelFormats(p); seedWow64ClassesLink(p); seedFonts(ctx, p); seedUserFolders(ctx, p)
            seedOleMarshalers(ctx, p)  // cross-process COM proxy-stubs (reach prefixes cloned before this seed)
            seedCryptoOids(ctx, p)     // Cryptography\OID table (reach prefixes cloned before this seed)
            seedWinTrust(ctx, p)       // wintrust providers + root certs (reach prefixes cloned before this seed)
            seedCryptoProvidersFull(ctx, p)  // full 64+32-bit CSP set (reach prefixes cloned before this seed)
            // Reach prefixes created before this seed existed (e.g. the BIAS
            // FX 2 prefix) so a CEF subprocess crash dies cleanly instead of
            // popping a stuck winedbg window. Marker-gated/idempotent.
            seedDisableCrashDialog(p)
            // dwrite font-family aliases — must reach existing prefixes too
            // (BIAS FX 2's Add panel crashed both CEF renderers without them).
            // Marker-gated + skips prefixes that already carry a Replacements
            // section.
            seedFontReplacements(p)
        }
        versionFile.writeText(expected)
        Log.i(TAG, "wine install ready in ${System.currentTimeMillis() - t0} ms")

        return Setup(
            wineRoot = wineRoot,
            winePrefix = winePrefix,
            wineBinary = File(wineRoot, "bin/wine"),
            wineServer = File(wineRoot, "bin/wineserver"),
            wineDllPath = File(wineRoot, "lib/wine/aarch64-windows"),
            nativeLibraryDir = nativeLibDir,
        )
    }

    // Rack restore can launch Wine as soon as READY_MARKER appears. Later
    // setup calls must also preserve any executable already mapped by Wine.
    private fun stageVstHosts(ctx: Context) {
        // build-all.sh permits builds without the VST3 SDK. Only absence
        // from the APK is optional. Opening a listed host must still succeed.
        val assets = checkNotNull(ctx.assets.list("")) { "Cannot list VST host assets" }
        for (name in listOf("vst_host.exe", "vst_host_x86.exe", "vst3_host.exe")) {
            val host = File(ctx.filesDir, name)
            if (name == "vst3_host.exe" && name !in assets) {
                Files.deleteIfExists(host.toPath())
                continue
            }
            val tmp = File.createTempFile(name, ".tmp", ctx.filesDir)
            try {
                ctx.assets.open(name).use { input ->
                    tmp.outputStream().use { output ->
                        check(input.copyTo(output) > 0) { "Empty VST host asset: $name" }
                    }
                }
                Os.rename(tmp.absolutePath, host.absolutePath)
            } finally {
                tmp.delete()
            }
        }
    }

    /** Extract `wine-fex-nls.tar.gz` from assets into <wineRoot>/share/wine.
     *  Wine looks at `<bin_dir>/../share/wine/nls/locale.nls` and similar at
     *  startup; the WINEDATADIR env var (set by WineHostProcess and honored
     *  by our patched wine ntdll) points at <wineRoot>/share/wine so the
     *  files end up at the path wine expects. NLS files are not executable
     *  so they don't need to live in jniLibs. */
    private fun extractNlsTarball(ctx: Context, wineRoot: File) {
        val target = File(wineRoot, "share/wine")
        target.mkdirs()
        // AAPT2 unwraps `.tar.gz` to `.tar` at build time (the APK zip will
        // re-deflate, no point double-compressing). Fall through to the
        // gzipped name if AAPT didn't unwrap (e.g. noCompress is set later).
        val (assetName, gzipped) = when {
            assetExists(ctx, "wine-fex-nls.tar") -> "wine-fex-nls.tar" to false
            assetExists(ctx, "wine-fex-nls.tar.gz") -> "wine-fex-nls.tar.gz" to true
            else -> {
                Log.w(TAG, "wine-fex-nls.tar(.gz) missing from assets")
                return
            }
        }
        try {
            ctx.assets.open(assetName).use { rawIn ->
                val src: InputStream = if (gzipped) GZIPInputStream(rawIn) else rawIn
                src.use { stream ->
                    val tar = TarReader(stream)
                    var nFiles = 0
                    while (true) {
                        val entry = tar.nextEntry() ?: break
                        if (entry.name.isEmpty()) continue
                        // Tarball is rooted at "nls/..."; we extract under share/wine/.
                        val dst = File(target, entry.name)
                        when (entry.type) {
                            TarEntry.Type.DIR -> dst.mkdirs()
                            TarEntry.Type.FILE -> {
                                dst.parentFile?.mkdirs()
                                FileOutputStream(dst).use { fos -> tar.copyEntryTo(fos) }
                                nFiles++
                            }
                            else -> { /* skip symlinks etc */ }
                        }
                    }
                    Log.i(TAG, "extracted $nFiles NLS files to ${target.absolutePath}")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "failed to extract $assetName: ${e.message}")
        }
    }

    /** Extract `turnip-libs.tar.gz` into <wineRoot>/turnip/. This is Turnip
     *  (Mesa's open-source Adreno Vulkan driver, libvulkan_freedreno.so) + the
     *  Khronos Vulkan loader (libvulkan.so.1) + the ICD manifest + all runtime
     *  deps, all Bionic-built. WineHostProcess points VSTPOC_VULKAN_LOADER at
     *  <turnip>/libvulkan.so.1 (loaded by win32u patch 0028 instead of the
     *  system libvulkan) and VK_ICD_FILENAMES at the manifest, so DXVK runs on
     *  Turnip — which implements VK_EXT_robustness2 nullDescriptor correctly,
     *  unlike the system Qualcomm driver. Files have .so.N SONAMEs so they
     *  can't ship in jniLibs. */
    private fun extractTurnipLibs(ctx: Context, wineRoot: File) {
        val target = File(wineRoot, "turnip")
        target.mkdirs()
        val (assetName, gzipped) = when {
            assetExists(ctx, "turnip-libs.tar") -> "turnip-libs.tar" to false
            assetExists(ctx, "turnip-libs.tar.gz") -> "turnip-libs.tar.gz" to true
            else -> {
                Log.w(TAG, "turnip-libs.tar(.gz) missing from assets — DXVK falls back to system driver")
                return
            }
        }
        try {
            ctx.assets.open(assetName).use { rawIn ->
                val src: InputStream = if (gzipped) GZIPInputStream(rawIn) else rawIn
                src.use { stream ->
                    val tar = TarReader(stream)
                    var nFiles = 0
                    while (true) {
                        val entry = tar.nextEntry() ?: break
                        if (entry.name.isEmpty()) continue
                        val dst = File(target, entry.name)
                        when (entry.type) {
                            TarEntry.Type.DIR -> dst.mkdirs()
                            TarEntry.Type.FILE -> {
                                dst.parentFile?.mkdirs()
                                FileOutputStream(dst).use { fos -> tar.copyEntryTo(fos) }
                                nFiles++
                            }
                            else -> { /* skip symlinks — the tarball ships real SONAME files */ }
                        }
                    }
                    Log.i(TAG, "extracted $nFiles Turnip files to ${target.absolutePath}")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "failed to extract $assetName: ${e.message}")
        }
    }

    /** Extract `mesa-zink-libs.tar.gz` into <wineRoot>/mesa/. Mesa's glvnd EGL +
     *  the Zink gallium driver (GL→Vulkan) + X11/glvnd deps + a STUB libLLVM
     *  (the real one is 133MB and zink never calls it). win32u's egl_init dlopens
     *  <mesa>/libEGL.so.1 (VSTPOC_EGL_LIBRARY) to give desktop-GL plugin editors
     *  (AmpliTube) a real GL 4.x context instead of Android GLES, so their
     *  desktop-GLSL shaders compile. zink runs on our Turnip (same as DXVK).
     *  Files have .so.N SONAMEs / non-lib names so they can't ship in jniLibs. */
    private fun extractMesaZinkLibs(ctx: Context, wineRoot: File) {
        val target = File(wineRoot, "mesa")
        target.mkdirs()
        // The asset pipeline gunzips *.tar.gz -> *.tar in the APK, so accept both.
        val (assetName, gzipped) = when {
            assetExists(ctx, "mesa-zink-libs.tar") -> "mesa-zink-libs.tar" to false
            assetExists(ctx, "mesa-zink-libs.tar.gz") -> "mesa-zink-libs.tar.gz" to true
            else -> {
                Log.w(TAG, "mesa-zink-libs.tar(.gz) missing from assets — GL plugin editors stay GLES")
                return
            }
        }
        try {
            ctx.assets.open(assetName).use { rawIn ->
                (if (gzipped) GZIPInputStream(rawIn) else rawIn).use { stream ->
                    val tar = TarReader(stream)
                    var nFiles = 0
                    while (true) {
                        val entry = tar.nextEntry() ?: break
                        if (entry.name.isEmpty()) continue
                        val dst = File(target, entry.name)
                        when (entry.type) {
                            TarEntry.Type.DIR -> dst.mkdirs()
                            TarEntry.Type.FILE -> {
                                dst.parentFile?.mkdirs()
                                FileOutputStream(dst).use { fos -> tar.copyEntryTo(fos) }
                                nFiles++
                            }
                            else -> { /* skip symlinks — real SONAME files are shipped */ }
                        }
                    }
                    Log.i(TAG, "extracted $nFiles Mesa-Zink files to ${target.absolutePath}")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "failed to extract mesa-zink-libs.tar.gz: ${e.message}")
        }
    }

    private fun assetExists(ctx: Context, name: String): Boolean = try {
        ctx.assets.open(name).close(); true
    } catch (_: java.io.IOException) {
        false
    }

    /** Extract `wine.inf` from APK assets to `<wineRoot>/share/wine/wine.inf`.
     *  wineboot reads this on `--update` to run the PreInstall + DefaultInstall
     *  sections that populate `HKCR\Interface\{IID}\ProxyStubClsid32` (and a
     *  lot of other registry state). Without it, `wineboot --update` exits
     *  immediately with a "failed to update ... wine.inf: No such file or
     *  directory" error and the registry stays incomplete.
     *  Idempotent: rewrites the file each call (cheap, ~150 KB). */
    private fun extractWineInf(ctx: Context, wineRoot: File) {
        if (!assetExists(ctx, "wine.inf")) {
            Log.w(TAG, "wine.inf missing from assets")
            return
        }
        val target = File(wineRoot, "share/wine/wine.inf")
        target.parentFile?.mkdirs()
        try {
            ctx.assets.open("wine.inf").use { input ->
                target.outputStream().use { out -> input.copyTo(out) }
            }
            Log.i(TAG, "extracted wine.inf to ${target.absolutePath} (${target.length()} bytes)")
        } catch (e: Exception) {
            Log.w(TAG, "failed to extract wine.inf: ${e.message}")
        }
    }

    /** Symlink every manifest ELF entry's wine path to its lib*.so in
     *  nativeLibraryDir. Runs every launch: the APK install path (and so the
     *  link targets) changes on every install/update. */
    private fun applyElfSymlinks(wineRoot: File, nativeLibDir: File, manifest: WineRuntimeManifest) {
        var ok = 0
        var fail = 0
        for (e in manifest.elf) {
            val target = File(nativeLibDir, e.lib)
            val link = File(wineRoot, e.relPath)
            link.parentFile?.mkdirs()
            unlinkIfExists(link)
            try {
                Os.symlink(target.absolutePath, link.absolutePath)
                ok++
            } catch (ex: ErrnoException) {
                Log.w(TAG, "symlink ${link.absolutePath} -> ${target.absolutePath} failed: ${ex.message}")
                fail++
            }
        }
        Log.i(TAG, "manifest v${manifest.schema} symlinks: $ok ok, $fail fail")
    }

    /** Create the WINEPREFIX directory layout. wine's wineboot populates the
     *  rest of drive_c on first run, but we pre-create dosdevices/c: and
     *  dosdevices/z: so paths inside the prefix resolve before wineboot
     *  finishes. Also seed drive_c/windows/system32 with symlinks to our
     *  PE DLLs — wine looks for early-init DLLs like libarm64ecfex.dll
     *  via the explicit `C:\windows\system32\<name>` path which maps to
     *  wineprefix/drive_c/windows/system32/. */
    private fun seedWinePrefix(winePrefix: File) {
        File(winePrefix, "drive_c/windows/system32").mkdirs()
        val dosdev = File(winePrefix, "dosdevices")
        dosdev.mkdirs()
        /* Pre-create a minimal system.reg + user.reg so our seedXxx functions
         * (installUiHostStub, seedActivatableClasses, applyVirtualDesktopRegistry,
         * etc.) can append CLSID/Interface entries BEFORE the first wine run.
         *
         * Without this, the seeding code bails ("system.reg missing → skip")
         * because wine hasn't bootstrapped the prefix yet, and the cloned
         * per-plugin prefix inherits a registry without CLSID_UIHostNoLaunch.
         * X50II then crashes inside effEditOpen on the NULL CoCreateInstance
         * return for that class (write fault at NULL+0x10 = IUnknown::Release
         * vtable slot).
         *
         * Header format matches what wineserver writes (server/registry.c
         * save_all_subkeys): "WINE REGISTRY Version 2" + "All keys relative"
         * + #arch=win64. Wine reads this fine on first run and merges in any
         * other defaults it wants (we end up with the union). */
        val systemReg = File(winePrefix, "system.reg")
        if (!systemReg.exists()) {
            systemReg.writeText(
                "WINE REGISTRY Version 2\n" +
                ";; All keys relative to \\\\Machine\n" +
                "\n#arch=win64\n"
            )
            Log.i(TAG, "pre-seeded minimal system.reg at ${systemReg.absolutePath}")
        }
        val userReg = File(winePrefix, "user.reg")
        if (!userReg.exists()) {
            userReg.writeText(
                "WINE REGISTRY Version 2\n" +
                ";; All keys relative to \\\\User\\\\S-1-5-21-0-0-0-1000\n" +
                "\n#arch=win64\n"
            )
            Log.i(TAG, "pre-seeded minimal user.reg at ${userReg.absolutePath}")
        }
        val userdefReg = File(winePrefix, "userdef.reg")
        if (!userdefReg.exists()) {
            userdefReg.writeText(
                "WINE REGISTRY Version 2\n" +
                ";; All keys relative to \\\\User\\\\.Default\n" +
                "\n#arch=win64\n"
            )
            Log.i(TAG, "pre-seeded minimal userdef.reg at ${userdefReg.absolutePath}")
        }
        val cDrive = File(dosdev, "c:")
        if (!cDrive.exists()) {
            try {
                Os.symlink("../drive_c", cDrive.absolutePath)
            } catch (e: ErrnoException) {
                Log.w(TAG, "dosdevices/c: symlink failed: ${e.message}")
            }
        }
        // z: -> "/". Without this, wine emits paths like \\?\unix\tmp\foo as
        // the current directory; some JUCE-based plugins recurse on that
        // format trying to walk up to a root and blow the stack inside
        // RtlGetCurrentDirectory_U. Lifted from master branch where the same
        // problem applies.
        val zDrive = File(dosdev, "z:")
        if (!zDrive.exists()) {
            try {
                Os.symlink("/", zDrive.absolutePath)
            } catch (e: ErrnoException) {
                Log.w(TAG, "dosdevices/z: symlink failed: ${e.message}")
            }
        }
    }

    /** Ensure C:\\users\\<user>\\Documents (and the other XDG-equivalents
     *  wineboot normally creates) exist. Anvil.dll's DllMain calls
     *  SHGetFolderPath(MY_DOCUMENTS) and returns FALSE if the path
     *  doesn't resolve — wineboot in our minimal Bionic config skips
     *  these folders, so we mkdir them ourselves. Observed 2026-05-18:
     *  Anvil.dll DllMain returned 0 / LoadLibraryA reported error 998
     *  the moment one of these missing-folder lookups failed. */
    /** Create the standard `C:\Program Files\` and `C:\Program Files (x86)\`
     *  directory tree + matching registry keys so installers (NSIS,
     *  InnoSetup, MSI) don't error out with "can't find Program Files
     *  directory" during InstallationDirectory= resolution. Wine's
     *  wineboot normally creates these, but our minimal setup skips
     *  the full wineboot run.
     *
     *  Idempotent — mkdirs is no-op when dirs exist, and we use the
     *  same v1 marker in user.reg to avoid duplicating registry lines. */
    fun seedProgramFilesDirs(winePrefix: File) {
        val driveC = File(winePrefix, "drive_c")
        if (!driveC.exists()) return
        val dirs = listOf(
            "Program Files",
            "Program Files/Common Files",
            "Program Files (x86)",
            "Program Files (x86)/Common Files",
        )
        for (rel in dirs) {
            File(driveC, rel).mkdirs()
        }
        // Wine's "current version" reg lookup (used by SHGetFolderPath
        // + GetWindowsDirectory + GetSystemWow64Directory) expects these
        // keys. Once seeded, wine returns the right paths to installers.
        val systemReg = File(winePrefix, "system.reg")
        if (!systemReg.exists()) return
        val marker = "vstpoc-program-files-v1"
        val existing = systemReg.readText()
        if (existing.contains(marker)) return
        val body = """

;; $marker
[Software\\Microsoft\\Windows\\CurrentVersion] 1779200000
"CommonFilesDir"="C:\\\\Program Files\\\\Common Files"
"CommonFilesDir (x86)"="C:\\\\Program Files (x86)\\\\Common Files"
"CommonW6432Dir"="C:\\\\Program Files\\\\Common Files"
"ProgramFilesDir"="C:\\\\Program Files"
"ProgramFilesDir (x86)"="C:\\\\Program Files (x86)"
"ProgramW6432Dir"="C:\\\\Program Files"
"ProgramFilesPath"="%ProgramFiles%"

"""
        systemReg.appendText(body)
        Log.i(TAG, "seeded Program Files directories + registry in ${winePrefix.absolutePath}")
    }

    /** Point wine's ARM64EC / WoW64 x86 emulator at FEX-Emu's DLLs.
     *
     *  wine 10.10 used the HODLL64/HODLL env vars to select the emulation
     *  DLL (libarm64ecfex.dll for x86_64-on-ARM64, libwow64fex.dll for
     *  i386). wine 11.x DROPPED that env mechanism: ntdll's
     *  load_arm64ec_module hardcodes a default of xtajit64.dll but reads
     *  the actual DLL name from HKLM\Software\Microsoft\Wow64\amd64
     *  (default value), and the i386 wow64 dispatcher reads
     *  ...\Wow64\x86. Without these, wine loads its xtajit stub and dies
     *  ("err:xtajit:ExitToX64 x64 emulation not implemented").
     *
     *  Seed both so wine 11.x loads C:\windows\system32\libarm64ecfex.dll
     *  (x64 EC) and libwow64fex.dll (i386) — the FEX DLLs WineSetup already
     *  symlinks into system32. The value is just the filename; wine
     *  prepends C:\windows\system32\. */
    fun seedWow64Emulator(winePrefix: File) {
        val systemReg = File(winePrefix, "system.reg")
        if (!systemReg.exists()) return
        val marker = "vstpoc-wow64-emulator-fex-v1"
        if (systemReg.readText().contains(marker)) return
        val body = """

;; $marker
[Software\\Microsoft\\Wow64\\amd64] 1779200000
@="libarm64ecfex.dll"

[Software\\Microsoft\\Wow64\\x86] 1779200000
@="libwow64fex.dll"

"""
        systemReg.appendText(body)
        Log.i(TAG, "seeded Wow64 emulator (FEX) registry in ${winePrefix.absolutePath}")
    }

    /** Stop wine from auto-launching winedbg on an unhandled exception.
     *
     *  BIAS FX 2 (and any CEF plugin) runs its renderer/gpu/utility roles in
     *  separate CefSubprocess.exe processes that we don't control and can't
     *  wrap with our VEH. When one hits a Chromium CHECK/IMMEDIATE_CRASH
     *  (int3 / ud2) — e.g. on the "Add" component browser — wine's default
     *  AeDebug handler spawns an INTERACTIVE winedbg that ATTACHES and
     *  SUSPENDS the crashed process: a stuck "Wine Debugger" window blits
     *  over the editor and the renderer never tears down so CEF can't
     *  respawn it. On a normal Chromium build a renderer crash just
     *  terminates and the browser respawns it — that's what we want here.
     *
     *  kernelbase start_debugger (dlls/kernelbase/debug.c) reads
     *  HKLM\…\AeDebug\{Debugger,Auto}. Auto=1 means "launch without asking"
     *  (Auto=0 would pop a MessageBox — worse). Point Debugger at a
     *  NON-EXISTENT exe: CreateProcessW fails → start_debugger logs an ERR and
     *  returns, BeingDebugged stays false → wine terminates the faulting
     *  process. No debugger, no window flash (vs cmd.exe /c exit, which can
     *  flash a console under our X server), clean death so CEF respawns the
     *  subprocess. Applies to every wine process in the prefix including the
     *  CefSubprocesses. */
    fun seedDisableCrashDialog(winePrefix: File) {
        val systemReg = File(winePrefix, "system.reg")
        if (!systemReg.exists()) return
        val marker = "vstpoc-no-crash-dialog-v1"
        if (systemReg.readText().contains(marker)) return
        val body = """

;; $marker
[Software\\Microsoft\\Windows NT\\CurrentVersion\\AeDebug] 1779200000
"Debugger"="C:\\windows\\system32\\vstpoc_nodebug.exe %ld %ld"
"Auto"="1"

"""
        systemReg.appendText(body)
        Log.i(TAG, "seeded AeDebug no-op (winedbg suppressed) in ${winePrefix.absolutePath}")
    }

    /** Seed HKCU\Software\Wine\Fonts\Replacements so DirectWrite font-family
     *  lookups for standard Windows families SUCCEED instead of failing.
     *
     *  Why: Blink/Skia (CEF plugins like BIAS FX 2) match fonts through wine's
     *  dwrite SYSTEM COLLECTION by family name — GDI's FontSubstitutes does NOT
     *  apply there. Our prefixes only carry Liberation/DejaVu/Tahoma+core
     *  families, so "Times New Roman", "Microsoft Sans Serif", "Segoe UI",
     *  emoji/CJK families etc. simply don't exist in the collection. Blink's
     *  FontCache::GetLastResortFallbackFont tries a hardcoded list of such
     *  names and hits NOTREACHED()/IMMEDIATE_CRASH when ALL of them fail —
     *  device-symbolized 2026-06-12 to libcef's FontCache TU (int3 at
     *  libcef+0x7A26589): clicking BIAS FX 2's "Add" panel (whose content
     *  forces a fallback for a glyph no shipped font covers) killed both CEF
     *  renderers → permanent white editor. wine's dwrite reads this key when
     *  building the system collection (dlls/dwrite/font.c
     *  fontcollection_add_replacements) and only applies entries whose family
     *  is absent, so over-seeding is harmless; win32u honors the same key for
     *  GDI. Mappings are metric-aware (Arial→Liberation Sans etc.); CJK/emoji
     *  families map to DejaVu Sans so the LOOKUP succeeds (glyphs may render
     *  as .notdef boxes, but the renderer survives). */
    private fun seedFontReplacements(winePrefix: File) {
        val userReg = File(winePrefix, "user.reg")
        if (!userReg.exists()) return
        val marker = "vstpoc-font-replacements-v1"
        val existing = userReg.readText()
        // Also skip if a Replacements section already exists (e.g. the
        // hand-seeded debug prefix) — appending a duplicate section would
        // make wine's registry load order ambiguous.
        if (existing.contains(marker) ||
            existing.contains("[Software\\\\Wine\\\\Fonts\\\\Replacements]")) return
        val body = """

;; $marker
[Software\\Wine\\Fonts\\Replacements] 1765500000
"Arial"="Liberation Sans"
"Arial Black"="Liberation Sans"
"Arial Unicode MS"="DejaVu Sans"
"Batang"="DejaVu Serif"
"Book Antiqua"="Liberation Serif"
"Calibri"="Liberation Sans"
"Cambria"="Liberation Serif"
"Candara"="Liberation Sans"
"Comic Sans MS"="DejaVu Sans"
"Consolas"="Liberation Mono"
"Corbel"="Liberation Sans"
"Courier New"="Liberation Mono"
"Franklin Gothic Medium"="Liberation Sans"
"Garamond"="Liberation Serif"
"Georgia"="Liberation Serif"
"Gulim"="DejaVu Sans"
"Helvetica"="Liberation Sans"
"Impact"="Liberation Sans"
"Lucida Console"="Liberation Mono"
"Lucida Sans Unicode"="DejaVu Sans"
"MS Gothic"="DejaVu Sans"
"MS PGothic"="DejaVu Sans"
"MS UI Gothic"="DejaVu Sans"
"Malgun Gothic"="DejaVu Sans"
"Meiryo"="DejaVu Sans"
"Microsoft JhengHei"="DejaVu Sans"
"Microsoft JhengHei UI"="DejaVu Sans"
"Microsoft Sans Serif"="Liberation Sans"
"Microsoft YaHei"="DejaVu Sans"
"Microsoft YaHei UI"="DejaVu Sans"
"PMingLiU"="DejaVu Sans"
"Palatino Linotype"="Liberation Serif"
"Segoe UI"="Liberation Sans"
"Segoe UI Emoji"="DejaVu Sans"
"Segoe UI Light"="Liberation Sans"
"Segoe UI Semibold"="Liberation Sans"
"Segoe UI Symbol"="DejaVu Sans"
"SimSun"="DejaVu Sans"
"Times New Roman"="Liberation Serif"
"Verdana"="DejaVu Sans"
"Yu Gothic"="DejaVu Sans"
"Yu Gothic UI"="DejaVu Sans"

"""
        userReg.appendText(body)
        Log.i(TAG, "seeded dwrite font Replacements in ${winePrefix.absolutePath}")
    }

    private fun seedUserFolders(ctx: Context, winePrefix: File) {
        // Wine derives the Windows profile name from the Unix username, which
        // on Android (Bionic getpwuid) is "u<userId>_a<appId>" for app uids:
        // userId = uid / 100000, appId = uid % 100000 - 10000. Match that
        // exactly so the dirs we create line up with the profile wine resolves
        // (e.g. uid 11110 -> "u0_a1110"; uid 1011110 on a secondary profile
        // -> "u10_a1110").
        val uid = ctx.applicationInfo.uid
        val username = "u${uid / 100000}_a${uid % 100000 - 10000}"
            .takeIf { it.matches(Regex("u\\d+_a\\d+")) }
            ?: System.getProperty("user.name")
            ?: "wine"
        // Our minimal Bionic config never runs the full wineboot, so the user
        // profile (C:\users\<user>\…) is never laid out. We create it
        // ourselves. Without these dirs, any plugin whose FIRST RUN generates
        // user data silently fails: SHGetFolderPath hands back a path that
        // doesn't exist, the write is dropped, and the editor hangs. BIAS FX 2
        // is the concrete case — it writes its FX/preset catalog under
        // Documents\{BIAS_Pedal,PositiveGrid} on first launch; with no
        // Documents dir GetAvailableFxs returns null and the CEF editor sticks
        // on "Loading". (This previously early-returned when the dir was
        // absent, so on device it never ran at all.)
        val userDir = File(winePrefix, "drive_c/users/$username")
        val folders = listOf(
            "Documents", "Documents/IRs",
            "Desktop", "Downloads", "Music",
            "Pictures", "Videos", "Contacts", "Favorites",
            "Links", "Searches",
            "AppData/Roaming", "AppData/Local", "AppData/Local/Temp",
            "AppData/LocalLow",
        )
        var created = 0
        for (rel in folders) {
            val f = File(userDir, rel)
            if (f.mkdirs()) created++
        }
        Log.i(TAG, "user folders seeded ($created new) under ${userDir.absolutePath}")
    }

    /** Copy bundled .ttf files into wineprefix/drive_c/windows/Fonts/.
     *  Wine's gdi32 enumerates fonts from there and matches by family
     *  name. Plugin UIs that ask for "Tahoma" / "Arial" / "MS Sans Serif"
     *  get the Liberation/DejaVu equivalents we ship — without these,
     *  freetype-built wine has no faces to render with and DrawText
     *  produces blank rectangles.
     *
     *  We also write font-substitution entries so requests by the
     *  Windows names resolve to our Liberation/DejaVu families. Wine
     *  matches HKLM\Software\Microsoft\Windows NT\CurrentVersion\
     *  FontSubstitutes first. */
    private fun seedFonts(ctx: Context, winePrefix: File) {
        val fontsDir = File(winePrefix, "drive_c/windows/Fonts")
        fontsDir.mkdirs()
        var copied = 0
        try {
            val names = ctx.assets.list("wine-fonts") ?: emptyArray()
            for (n in names) {
                if (!n.endsWith(".ttf")) continue
                val dst = File(fontsDir, n)
                if (dst.exists() && dst.length() > 0) continue
                ctx.assets.open("wine-fonts/$n").use { input ->
                    dst.outputStream().use { out -> input.copyTo(out) }
                }
                copied++
            }
            Log.i(TAG, "seedFonts: copied $copied fonts to ${fontsDir.absolutePath} (${names.size} available)")
        } catch (e: Exception) {
            Log.w(TAG, "seedFonts failed: ${e.message}")
        }
        seedFontRegistry(winePrefix, fontsDir)
        seedFontSubstitutes(winePrefix)
    }

    /** Register every .ttf in the prefix Fonts dir under
     *  HKLM\\Software\\Microsoft\\Windows NT\\CurrentVersion\\Fonts with a
     *  FULL path. This is what DirectWrite reads — unlike the GDI Fonts-dir
     *  scan (which our freetype-built wine does not surface to dwrite) and
     *  unlike FontSubstitutes (GDI-only, dwrite ignores them). Without these
     *  entries Chromium/CEF's dwrite font collection is empty of TrueType
     *  faces, CreateSkTypeface() fails for the system UI font, and
     *  gfx::win::SystemFonts re-enters GetSystemFont infinitely (a FEX
     *  manually-mapped-region miscompile turns the re-entry guard into an
     *  unbounded recursion -> GDI handle exhaustion -> black editor).
     *
     *  wine's load_registry_fonts() only add_font_resource()s entries whose
     *  value begins with '\\' (a full path), so we must write the absolute
     *  C:\\windows\\Fonts\\<file> path, not a bare filename. The key name is
     *  cosmetic — dwrite enumerates each face by its internal name table, so
     *  wine's real tahoma.ttf surfaces as "Tahoma", system.ttf as "System",
     *  etc., exactly as on a stock wine install. */
    private fun seedFontRegistry(winePrefix: File, fontsDir: File) {
        val systemReg = File(winePrefix, "system.reg")
        if (!systemReg.exists()) return  // wineboot hasn't run yet; reapply next launch
        val marker = "#vstpoc-font-registry-v1"
        val text = systemReg.readText()
        // Idempotency: wineserver rewrites system.reg on flush and DROPS the
        // bare "#" comment marker (it's not a real key), so checking the marker
        // alone would re-append the whole block every launch. Also key off a
        // real registry VALUE that survives the rewrite — wine's lowercase
        // "tahoma.ttf" path only appears in this block (the old alias hack used
        // capitalized "Tahoma.ttf"), so its presence means we already seeded.
        if (text.contains(marker) || text.contains("tahoma.ttf")) return
        val ttfs = fontsDir.listFiles { f -> f.name.endsWith(".ttf", true) }
            ?.sortedBy { it.name } ?: return
        if (ttfs.isEmpty()) return
        val sb = StringBuilder()
        sb.append("\n").append(marker).append("\n")
        sb.append("[Software\\\\Microsoft\\\\Windows NT\\\\CurrentVersion\\\\Fonts]\n")
        for (f in ttfs) {
            val stem = f.name.removeSuffix(".ttf").removeSuffix(".TTF")
            // value: C:\windows\Fonts\<file>  (each backslash doubled for .reg)
            sb.append("\"").append(stem).append(" (TrueType)\"=")
                .append("\"C:\\\\windows\\\\Fonts\\\\").append(f.name).append("\"\n")
        }
        sb.append("\n")
        systemReg.appendText(sb.toString())
        Log.i(TAG, "seedFontRegistry: registered ${ttfs.size} fonts (full-path) for DirectWrite in system.reg")
    }

    /** Append HKLM\\Software\\Microsoft\\Windows NT\\CurrentVersion\\
     *  FontSubstitutes mappings to system.reg so wine resolves
     *  "Tahoma" / "Arial" / etc to the Liberation faces we ship. */
    private fun seedFontSubstitutes(winePrefix: File) {
        val systemReg = File(winePrefix, "system.reg")
        if (!systemReg.exists()) return  // wineboot hasn't run yet; reapply next launch
        val marker = "\"Tahoma\"=\"Liberation Sans\""
        val text = systemReg.readText()
        if (text.contains(marker)) return  // already seeded
        /* wineboot's default registry already has a
         *   [Software\Microsoft\Windows NT\CurrentVersion\FontSubstitutes]
         * section (with only "MS Shell Dlg"="Tahoma"). Appending another
         * block with the same key name works — wine's registry loader
         * merges entries when sections are listed twice. */
        val body = """

[Software\\Microsoft\\Windows NT\\CurrentVersion\\FontSubstitutes]
"Arial"="Liberation Sans"
"Arial Black"="Liberation Sans"
"Arial Bold"="Liberation Sans Bold"
"Arial Narrow"="Liberation Sans Narrow"
"Courier"="Liberation Mono"
"Courier New"="Liberation Mono"
"Fixedsys"="Liberation Mono"
"Helv"="Liberation Sans"
"Helvetica"="Liberation Sans"
"MS Sans Serif"="Liberation Sans"
"MS Serif"="Liberation Serif"
"MS Shell Dlg"="Liberation Sans"
"MS Shell Dlg 2"="Liberation Sans"
"System"="Liberation Sans"
"Tahoma"="Liberation Sans"
"Times"="Liberation Serif"
"Times New Roman"="Liberation Serif"
"Trebuchet MS"="Liberation Sans"
"Verdana"="Liberation Sans"

"""
        systemReg.appendText(body)
        Log.i(TAG, "seeded FontSubstitutes (Arial/Tahoma/… → Liberation) in system.reg")
    }

    /** Register the RpcSs (Remote Procedure Call) service in system.reg.
     *
     *  Without this, wine's combase logs `err:ole:start_rpcss Failed to
     *  open RpcSs service` whenever a plugin calls CoMarshalInterface,
     *  and dispatches RPC_S_SERVER_UNAVAILABLE — X50II's offline-activation
     *  Register-button handler hits this and silently fails.
     *
     *  The default registration would come from wine.inf's
     *  [DefaultInstall.Services] AddService=RpcSs,0,RpcSsService, but we
     *  deliberately don't extract wine.inf (see the comment above
     *  extractWineInf — wineboot's update_wineprefix triggers winedevice/
     *  menubuilder hooks that don't work in our Bionic env). So we replicate
     *  the [RpcSsService] section's effect directly here. */
    private fun seedRpcSsService(winePrefix: File) {
        val systemReg = File(winePrefix, "system.reg")
        if (!systemReg.exists()) return
        /* Marker includes "ImagePath\"=hex(2):" so any pre-existing entry
         * written in our older "str(2)" format gets re-seeded (the loader
         * was rejecting the older format and dropping the key on first
         * wineserver shutdown). */
        val marker = "ImagePath\"=hex(2):"
        val text = systemReg.readText()
        if (text.contains(marker) &&
            text.contains("[System\\\\CurrentControlSet\\\\Services\\\\RpcSs]")) return
        /* Wine reg format requires a unix-timestamp suffix on the key
         * header — without it the SERVER rewrites system.reg and drops
         * the key on the first wineserver shutdown. ImagePath uses
         * hex(2): (REG_EXPAND_SZ) encoded as UTF-16LE bytes (wine's
         * canonical service path format); plain REG_SZ works in theory
         * but the loader picks up the REG_EXPAND_SZ flag based on type
         * and a downstream %SystemRoot% expansion path expects it. */
        val nowSec = System.currentTimeMillis() / 1000
        val imagePath = "C:\\windows\\system32\\rpcss.exe"
        val expandSzHex = buildString {
            for (ch in imagePath) {
                append("%02x,%02x,".format(ch.code and 0xff, (ch.code ushr 8) and 0xff))
            }
            // NUL terminator (UTF-16LE 0x0000)
            append("00,00")
        }
        val body = """

[System\\CurrentControlSet\\Services\\RpcSs] $nowSec
"ImagePath"=hex(2):$expandSzHex
"DisplayName"="Remote Procedure Call (RPC)"
"Description"="RPC service"
"Type"=dword:00000020
"Start"=dword:00000003
"ErrorControl"=dword:00000001
"ObjectName"="LocalSystem"

"""
        systemReg.appendText(body)
        Log.i(TAG, "seeded RpcSs service registration in system.reg")
    }

    /** Seed the Microsoft cryptographic service provider (CSP) registrations
     *  into system.reg.
     *
     *  Our prefix deliberately never runs wine.inf / rsaenh's DllRegisterServer
     *  (wineboot's update path hangs in our Bionic env — see ensure()), so
     *  HKLM\Software\Microsoft\Cryptography\Defaults\Provider\* ends up EMPTY.
     *  wine's advapi32 CryptAcquireContext(named-provider) has no fallback: it
     *  opens that key and returns NTE_KEYSET_NOT_DEF if absent (crypt.c ~L434),
     *  and reads "Image Path" which MUST be REG_SZ (crypt.c ~L456) to load the
     *  CSP DLL. All wine CSPs are implemented by rsaenh.dll.
     *
     *  Symptom this fixes: AmpliTube 5's authorization thread calls
     *  CryptAcquireContext("Microsoft Enhanced RSA and AES Cryptographic
     *  Provider", PROV_RSA_AES). With the key missing it fails ~11k times in a
     *  tight loop, never validates the license, never writes UserSerial; its
     *  editor threads then busy-spin forever re-reading UserSerial and the GUI
     *  never renders (blank screen, audio works). */
    private fun seedCryptoProviders(winePrefix: File) {
        val systemReg = File(winePrefix, "system.reg")
        if (!systemReg.exists()) return
        val markerKey = "Defaults\\\\Provider\\\\Microsoft Enhanced RSA and AES " +
            "Cryptographic Provider]"
        if (systemReg.readText().contains(markerKey)) return
        val now = System.currentTimeMillis() / 1000
        // name -> PROV_* type. All implemented by rsaenh.dll.
        val providers = listOf(
            "Microsoft Base Cryptographic Provider v1.0" to 1,
            "Microsoft Enhanced Cryptographic Provider v1.0" to 1,
            "Microsoft Strong Cryptographic Provider" to 1,
            "Microsoft Enhanced RSA and AES Cryptographic Provider" to 24,
        )
        // Default provider per type (CRYPT_GetTypeKeyName lookup, no name given).
        val types = listOf(
            1 to "Microsoft Strong Cryptographic Provider",
            24 to "Microsoft Enhanced RSA and AES Cryptographic Provider",
        )
        val sb = StringBuilder("\n")
        for ((name, type) in providers) {
            sb.append(
                "[Software\\\\Microsoft\\\\Cryptography\\\\Defaults\\\\Provider\\\\$name] $now\n"
            )
            sb.append("\"Image Path\"=\"rsaenh.dll\"\n")        // REG_SZ (required)
            sb.append("\"Type\"=dword:%08x\n".format(type))
            sb.append("\"SigInFile\"=dword:00000000\n\n")
        }
        for ((type, name) in types) {
            sb.append(
                ("[Software\\\\Microsoft\\\\Cryptography\\\\Defaults\\\\" +
                    "Provider Types\\\\Type %03d] $now\n").format(type)
            )
            sb.append("\"Name\"=\"$name\"\n")
            sb.append("\"TypeName\"=\"RSA Full (Signature and Key Exchange)\"\n\n")
        }
        systemReg.appendText(sb.toString())
        Log.i(TAG, "seeded Microsoft crypto providers in ${winePrefix.name}/system.reg")
    }

    /** Seed the standard OLE/DCOM/Automation interface proxy-stub registrations
     *  handled by wine's in-box marshalers (ole32 {00000320}, oleaut32, rpcrt4,
     *  combase) — IRemUnknown, IStream, IDispatch, ITypeInfo, IMoniker, … (879
     *  interfaces) — plus the marshaler CLSIDs themselves.
     *
     *  Same root cause as [seedCryptoProviders]/[seedComClasses]: our prefix never
     *  runs the COM-core self-registration a full `wineboot -i` would do, so
     *  HKCR\Interface\{IID}\ProxyStubClsid32 is empty for these. Without them,
     *  CoUnmarshalInterface returns REGDB_E_IIDNOTREG for ANY cross-process COM
     *  call — e.g. the InstallShield engine ↔ ISBEW64 worker IPC the iLok
     *  installer uses: IRemUnknown {00000131} marshaling fails thousands of times
     *  and the install rolls back at InstallFinalize. (wine.inf's RegisterDlls
     *  does NOT provide these — IRemUnknown isn't in wine.inf at all; it's a static
     *  OLE registration.) Data extracted verbatim from a full desktop wine 11.9
     *  prefix (res/raw/ole_marshalers.reg, wine system.reg format).
     *
     *  Marker = IDispatch {00020400} (present only once the full in-box marshaler
     *  set is seeded; bump to a newer interface if the .reg is ever regenerated
     *  wider, so prefixes seeded by an older build re-seed). */
    private fun seedOleMarshalers(ctx: Context, winePrefix: File) {
        val systemReg = File(winePrefix, "system.reg")
        if (!systemReg.exists()) return
        val marker = "Interface\\\\{00020400-0000-0000-C000-000000000046}]"
        if (systemReg.readText().contains(marker)) return
        val reg = try {
            ctx.resources.openRawResource(com.varcain.vsthost.R.raw.ole_marshalers)
                .bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            Log.w(TAG, "seedOleMarshalers: ole_marshalers raw resource missing: ${e.message}")
            return
        }
        // Append the proxy-stub sections (wine system.reg format, headerless). A
        // leading newline separates them from the file's last section.
        systemReg.appendText("\n" + reg)
        Log.i(TAG, "seeded OLE/DCOM marshalers (${reg.length} bytes) in ${winePrefix.name}/system.reg")
    }

    /** Register the COM classes, ProgIDs and type libraries of the wine DLLs that
     *  installers and their custom actions create: ShellLink (the shortcuts every
     *  Inno/NSIS/MSI installer makes), TaskbarList, Shell.Application, the
     *  VBScript/JScript engines plus the MSI Session typelib (script custom
     *  actions), Scripting.FileSystemObject, ADODB.Stream, MSXML, WMI
     *  (WbemLocator, winmgmts:), WinHttpRequest, the HNetCfg firewall objects
     *  and InternetShortcut. CLSIDs go in both the 64-bit and the Wow6432Node
     *  (32-bit) view.
     *
     *  Same root cause as [seedComClasses]: wine.inf's RegisterDlls never runs.
     *  The 32-bit Gateway installer's CoCreateInstance(CLSID_ShellLink) failed
     *  "class not registered" for every shortcut. Data: res/raw/com_classes.reg,
     *  generated by scripts/gen-com-classes-reg.py from the DLLs' own
     *  WINE_REGISTRY scripts.
     *
     *  Only for prefixes an installer or manager runs in, right before it runs
     *  (wineserver down): not the base or imported-plugin prefixes, so working
     *  plugins don't see new WMI/MSXML/script classes (copy-protection
     *  fingerprints). Plugins installed by an .exe run in that prefix or a
     *  clone of it, as on desktop wine. The marker is the .reg's last line, a
     *  sentinel carrying a hash of the data, so an interrupted append or
     *  regenerated data is appended again. */
    fun seedComRegistrations(ctx: Context, winePrefix: File) {
        val systemReg = File(winePrefix, "system.reg")
        if (!systemReg.exists()) return
        val reg = try {
            ctx.resources.openRawResource(com.varcain.vsthost.R.raw.com_classes)
                .bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            Log.w(TAG, "seedComRegistrations: com_classes raw resource missing: ${e.message}")
            return
        }
        val marker = reg.trimEnd().substringAfterLast('\n')
        if (systemReg.readText().contains(marker)) return
        systemReg.appendText("\n" + reg)
        Log.i(TAG, "seeded COM class registrations (${reg.length} bytes) in ${winePrefix.name}/system.reg")
    }

    /** Seed the `Cryptography\OID` function table (+ Provider Types) — 194 OID
     *  encode/decode/SIP-verify function registrations, including the SHA256
     *  catalog-verify path (CryptSIPDllVerifyIndirectData). Like [seedOleMarshalers]
     *  these come from the COM/crypto self-registration our minimal prefix skips,
     *  so without them any Authenticode/catalog signature check fails — e.g. the
     *  iLok installer's PreInstallDriverCheck SHA256 probe returns 0 and the MSI
     *  rolls back before InstallFinalize. (seedCryptoProviders only registers the
     *  4 CSP name keys, not this OID function map.) Data extracted verbatim from a
     *  full desktop wine 11.9 prefix (res/raw/crypto_oids.reg).
     *  Marker = the CertDllOpenStoreProv OID key. */
    private fun seedCryptoOids(ctx: Context, winePrefix: File) {
        val systemReg = File(winePrefix, "system.reg")
        if (!systemReg.exists()) return
        val marker = "\\\\OID\\\\EncodingType 0\\\\CertDllOpenStoreProv"
        if (systemReg.readText().contains(marker)) return
        val reg = try {
            ctx.resources.openRawResource(com.varcain.vsthost.R.raw.crypto_oids)
                .bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            Log.w(TAG, "seedCryptoOids: crypto_oids raw resource missing: ${e.message}")
            return
        }
        systemReg.appendText("\n" + reg)
        Log.i(TAG, "seeded Cryptography OID table (${reg.length} bytes) in ${winePrefix.name}/system.reg")
    }

    /** Seed the wintrust trust-provider registrations (Cryptography\Providers\
     *  Trust\*) and the trusted ROOT CA certificates (SystemCertificates\Root\
     *  Certificates\*). Together with [seedCryptoOids] these let WinVerifyTrust
     *  actually validate a SHA256-signed catalog (the OID table alone only covers
     *  the capability probe). Our minimal prefix has ZERO trust providers and ZERO
     *  root certs, so WinVerifyTrust can't verify a driver/Authenticode catalog —
     *  e.g. the iLok installer's DEFERRED PreInstallDriverCheck (the real
     *  driver-catalog verify, which InstallShield runs regardless of ADDLOCAL)
     *  fails → "Windows 7 require SHA256 support" → InstallFinalize rolls back.
     *  Data extracted verbatim from a full desktop wine 11.9 prefix
     *  (res/raw/wintrust.reg). Marker = the FinalPolicy trust-provider key. */
    private fun seedWinTrust(ctx: Context, winePrefix: File) {
        val systemReg = File(winePrefix, "system.reg")
        if (!systemReg.exists()) return
        val marker = "Providers\\\\Trust\\\\FinalPolicy"
        if (systemReg.readText().contains(marker)) return
        val reg = try {
            ctx.resources.openRawResource(com.varcain.vsthost.R.raw.wintrust)
                .bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            Log.w(TAG, "seedWinTrust: wintrust raw resource missing: ${e.message}")
            return
        }
        systemReg.appendText("\n" + reg)
        Log.i(TAG, "seeded wintrust providers + root certs (${reg.length} bytes) in ${winePrefix.name}/system.reg")
    }

    /** Seed the FULL Cryptographic Service Provider (CSP) registrations in BOTH
     *  the 64-bit and Wow6432Node (32-bit) views (Cryptography\Defaults\Provider
     *  + Provider Types + Calais). [seedCryptoProviders] only writes 4 CSPs in the
     *  64-bit view; the entire 32-bit view is absent. The iLok installer's SHA256
     *  driver prerequisite runs in 32-bit InstallScript code, which reads the
     *  Wow6432Node CSPs — without the 32-bit "Microsoft Enhanced RSA and AES
     *  Cryptographic Provider" (PROV_RSA_AES, the SHA256-capable CSP),
     *  CryptAcquireContext fails and PreInstallDriverCheck reports "no SHA256
     *  support". A full desktop wine 11.9 prefix with these installs the LM fine.
     *  Data: res/raw/crypto_providers.reg. Marker = the 32-bit Enhanced RSA+AES key. */
    private fun seedCryptoProvidersFull(ctx: Context, winePrefix: File) {
        val systemReg = File(winePrefix, "system.reg")
        if (!systemReg.exists()) return
        val marker = "Wow6432Node\\\\Microsoft\\\\Cryptography\\\\Defaults\\\\Provider\\\\Microsoft Enhanced RSA"
        if (systemReg.readText().contains(marker)) return
        val reg = try {
            ctx.resources.openRawResource(com.varcain.vsthost.R.raw.crypto_providers)
                .bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            Log.w(TAG, "seedCryptoProvidersFull: crypto_providers raw resource missing: ${e.message}")
            return
        }
        systemReg.appendText("\n" + reg)
        Log.i(TAG, "seeded full CSP set (both views, ${reg.length} bytes) in ${winePrefix.name}/system.reg")
    }

    /** Register the COM classes (HKCR\CLSID) of a few wine DLLs that plugins
     *  CoCreateInstance but that aren't registered in our prefix.
     *
     *  Same root cause as [seedCryptoProviders]: we skip wine.inf / wineboot's
     *  RegisterDlls, so almost no COM class is registered (only the ~6 we seed).
     *  When a plugin's CoCreateInstance hits REGDB_E_CLASSNOTREG, some plugins
     *  RETRY on the failure path and recurse until the thread STACK OVERFLOWS,
     *  killing the editor UI thread → black screen (observed: BIAS FX 2's UI
     *  uses DirectManipulation + msctf + mmdevapi). Registering CLSID →
     *  InprocServer32 → the (already-symlinked) DLL makes CoCreateInstance
     *  return an object (wine's real/stub impl) instead, breaking the recursion.
     */
    private fun seedComClasses(winePrefix: File) {
        val systemReg = File(winePrefix, "system.reg")
        if (!systemReg.exists()) return
        // Marker = the newest-added class; bump when adding more so it re-seeds.
        val marker = "Classes\\\\CLSID\\\\{3ad05575-8857-4850-9277-11b85bdb8e09}]"
        if (systemReg.readText().contains(marker)) return
        val now = System.currentTimeMillis() / 1000
        // clsid, friendly name, providing DLL, ThreadingModel
        data class Com(val clsid: String, val name: String, val dll: String, val threading: String)
        val classes = listOf(
            // DirectManipulation (touch/pan-zoom gesture API) — BIAS FX 2 UI.
            Com("54e211b6-3650-4f75-8334-fa359598e1c5", "DirectManipulationManager", "directmanipulation.dll", "Both"),
            Com("99793286-77cc-4b57-96db-3b354f6f9fb5", "DirectManipulationSharedManager", "directmanipulation.dll", "Both"),
            Com("79dea627-a08a-43ac-8ef5-6900b9299126", "DCompManipulationCompositor", "directmanipulation.dll", "Both"),
            // Text Services Framework (text input) — full set; plugins walk it.
            Com("529a9e6b-6587-4f23-ab9e-9c7d683e3c50", "TF_ThreadMgr", "msctf.dll", "Apartment"),
            Com("33c53a50-f456-4884-b049-85fd643ecfed", "TF_InputProcessorProfiles", "msctf.dll", "Apartment"),
            Com("a4b544a1-438d-4b41-9325-869523e2d6c7", "TF_CategoryMgr", "msctf.dll", "Apartment"),
            Com("ebb08c45-6c4a-4fdc-ae53-4eb8c4c7db8e", "TF_LangBarMgr", "msctf.dll", "Apartment"),
            Com("3ce74de4-53d3-4d74-8b83-431b3828ba53", "TF_DisplayAttributeMgr", "msctf.dll", "Apartment"),
            // Core Audio device enumerator.
            Com("bcde0395-e52f-467c-8e3d-c4579291692e", "MMDeviceEnumerator", "mmdevapi.dll", "Both"),
            // Windows Parental Controls (BIAS FX 2 probes it during UI init).
            Com("e77cc89b-7401-4c04-8ced-149db35add04", "WindowsParentalControls", "wpc.dll", "Both"),
            // Shell IFileOperation — Chromium/Electron's download rename
            // (intermediate GUID.tmp → target) CoCreates it; unregistered →
            // EVERY download interrupts at ~40ms with 0 bytes on disk
            // (IK Product Manager). Desktop wine works because wine.inf
            // registers it there.
            Com("3ad05575-8857-4850-9277-11b85bdb8e09", "Copy/Move/Rename/Delete/Link Object", "shell32.dll", "Apartment"),
        )
        val sb = StringBuilder("\n")
        for (c in classes) {
            sb.append("[Software\\\\Classes\\\\CLSID\\\\{${c.clsid}}] $now\n")
            sb.append("@=\"${c.name}\"\n\n")
            sb.append("[Software\\\\Classes\\\\CLSID\\\\{${c.clsid}}\\\\InprocServer32] $now\n")
            sb.append("@=\"C:\\\\windows\\\\system32\\\\${c.dll}\"\n")
            sb.append("\"ThreadingModel\"=\"${c.threading}\"\n\n")
        }
        systemReg.appendText(sb.toString())
        Log.i(TAG, "seeded COM class registrations in ${winePrefix.name}/system.reg")
    }

    /** Register the WIC bitmap decoders (PNG/JPEG/BMP/GIF/TIFF/ICO) into the prefix.
     *  wine.inf is absent from our minimal tree, so wineboot never ran the built-in
     *  windowscodecs COM/category registrations ("failed to update … wine.inf" in
     *  every log). Without them, WICImagingFactory::CreateDecoder enumerates the
     *  CATID_WICBitmapDecoders category, finds nothing whose ContainerFormat matches,
     *  and returns null — so ANY plugin that loads its skin via WIC/GDI+
     *  (GdipLoadImageFromStream) gets a null bitmap and falls back to a bare render.
     *  6505Red showed only its own vector "graph-paper" grid because its 4 embedded
     *  PNG skins never decoded. windowscodecs.dll itself ships (built with libpng);
     *  it just needs registering. Same class as seedComClasses, but WIC needs the
     *  fuller schema that dlls/windowscodecs/regsvr.c::register_decoders writes: the
     *  "ContainerFormat" value (what CreateDecoder matches on — load-bearing) plus the
     *  CATID_WICBitmapDecoders\Instance\<clsid> entry so the enumerator finds it.
     *  Purely additive registry entries for a shipped built-in DLL → safe for all
     *  plugins. */
    private fun seedWicDecoders(winePrefix: File) {
        val systemReg = File(winePrefix, "system.reg")
        if (!systemReg.exists()) return
        val catid = "7ed96837-96f0-4812-b211-f13c24117ed3"      // CATID_WICBitmapDecoders
        val marker = "Wow6432Node\\\\CLSID\\\\{$catid}\\\\Instance\\\\{389ea17b" // 32-bit PNG instance = dual-view seeded
        if (systemReg.readText().contains(marker)) return
        val now = System.currentTimeMillis() / 1000
        val vendorMs = "{f0e749ca-edef-4589-a73a-ee0e626a2a2b}"  // GUID_VendorMicrosoft
        // clsid, container-format guid, friendly name, mime types, file extensions
        data class Dec(val clsid: String, val container: String, val name: String, val mime: String, val ext: String)
        val decoders = listOf(
            Dec("389ea17b-5078-4cde-b6ef-25c15175c751", "1b7cfaf4-713f-473c-bbcd-6137425faeaf", "PNG Decoder",  "image/png",  ".png"),
            Dec("9456a480-e88b-43ea-9e73-0b2d9b71b1ca", "19e4a5aa-5662-4fc5-a0c0-1758028e1057", "JPEG Decoder", "image/jpeg", ".jpeg,.jpe,.jpg,.jfif,.exif"),
            Dec("6b462062-7cbf-400d-9fdb-813dd10f2778", "0af1d87e-fcfe-4188-bdeb-a7906471cbe3", "BMP Decoder",  "image/bmp",  ".bmp,.dib,.rle"),
            Dec("381dda3c-9ce9-4834-a23e-1f98f8fc52be", "1f8a5601-7d4d-4cbd-9c82-1bc8d4eeb9a5", "GIF Decoder",  "image/gif",  ".gif"),
            Dec("b54e85d9-fe23-499f-8b88-6acea713752b", "163bcc30-e2e9-4f0b-961d-a3e9fdb788a3", "TIFF Decoder", "image/tiff,image/tif", ".tiff,.tif"),
            Dec("c61bfcdf-2e0f-4aad-a8d7-e06bafebcdfe", "a3a860c4-338f-4c17-919a-fba4b5628f21", "ICO Decoder",  "image/ico,image/x-icon", ".ico,.icon"),
        )
        val sb = StringBuilder("\n")
        // Write BOTH the 64-bit (CLSID) and 32-bit (Wow6432Node\CLSID) views. 6505Red is a
        // 32-bit (i386) plugin, and wine redirects a WoW64 process's COM/registry lookups to
        // the Wow6432Node view (server/registry.c). The 64-bit-only seed (like seedComClasses,
        // fine for 64-bit editors) is invisible to it → CreateDecoder COMPONENTNOTFOUND → the
        // plugin's vector-grid fallback. Same dual-view need as seedCryptoProvidersFull.
        val views = listOf("Software\\\\Classes\\\\CLSID", "Software\\\\Classes\\\\Wow6432Node\\\\CLSID")
        for (view in views) for (d in decoders) {
            // CLSID key + metadata — "ContainerFormat" is what CreateDecoder matches on.
            sb.append("[$view\\\\{${d.clsid}}] $now\n")
            sb.append("@=\"${d.name}\"\n")
            sb.append("\"ContainerFormat\"=\"{${d.container}}\"\n")
            sb.append("\"Vendor\"=\"$vendorMs\"\n")
            sb.append("\"MimeTypes\"=\"${d.mime}\"\n")
            sb.append("\"FileExtensions\"=\"${d.ext}\"\n\n")
            // InprocServer32 → the shipped codec DLL.
            sb.append("[$view\\\\{${d.clsid}}\\\\InprocServer32] $now\n")
            sb.append("@=\"C:\\\\windows\\\\system32\\\\windowscodecs.dll\"\n")
            sb.append("\"ThreadingModel\"=\"Both\"\n\n")
            // Category Instance → so the WICImagingFactory enumerator finds it.
            sb.append("[$view\\\\{$catid}\\\\Instance\\\\{${d.clsid}}] $now\n")
            sb.append("@=\"${d.name}\"\n")
            sb.append("\"CLSID\"=\"{${d.clsid}}\"\n\n")
        }
        systemReg.appendText(sb.toString())
        Log.i(TAG, "seeded WIC bitmap decoders in ${winePrefix.name}/system.reg")
    }

    /** Create the WoW64 `HKLM\Software\Wow6432Node\Classes` registry SYMLINK that
     *  wine.inf's [Wow64] section installs (loader/wine.inf.in L1149) — absent here
     *  because wine.inf never ran in our minimal prefix. A 32-bit (WoW64) process's
     *  access to HKLM\Software\Classes (i.e. HKCR) is redirected to
     *  Software\Wow6432Node\Classes, which MUST be a REG_LINK pointing at
     *  \Registry\Machine\Software\Classes\Wow6432Node (the real 32-bit class storage).
     *  Without that symlink the key is a bare empty node, so a 32-bit plugin sees NO
     *  class registrations at all — which is why [seedWicDecoders]' correctly-placed
     *  Software\Classes\Wow6432Node\CLSID entries stayed invisible and 6505Red's
     *  WICImagingFactory::CreateDecoder returned COMPONENTNOTFOUND (skin PNGs never
     *  decoded → vector-grid fallback). A symlink is a REG_LINK (`#link`) value the
     *  plain-text seeders can't emit, so we generate the UTF-16LE hex(6) target (no
     *  trailing NUL — matches wine's on-disk symlinks) and convert the bare key in
     *  place. */
    private fun seedWow64ClassesLink(winePrefix: File) {
        val systemReg = File(winePrefix, "system.reg")
        if (!systemReg.exists()) return
        val orig = systemReg.readText()
        var text = orig
        // SCRUB residue from the pre-fix buggy seed (the Regex.replace backslash-collapse, since
        // fixed). Runs even on already-symlinked prefixes so corrupted ones self-heal:
        //  (a) the malformed SINGLE-backslash [Software\Wow6432Node\Classes] block — wine parses it
        //      as a garbage key; on some prefixes the wineserver turned it into a self-link on the
        //      real 32-bit storage that killed the whole Wow6432Node\CLSID subtree (3504 errors);
        //  (b) defensively, a #link wrongly left on the real storage [Software\\Classes\\Wow6432Node].
        // (a) matches one backslash (`\\` in a raw regex), so it can't hit the correct double-bs key.
        text = text.replace(Regex("""\[Software\\Wow6432Node\\Classes\][^\[]*?\n\n"""), "")
        text = text.replace(
            Regex("""(\[Software\\\\Classes\\\\Wow6432Node\] \d+\r?\n(?:#time=[0-9a-fA-F]+\r?\n)?)#link\r?\n"SymbolicLinkValue"=[^\[]*?\n\n"""),
            "$1\n")
        // Ensure the correct symlink exists (skip if the Classes key block already carries a #link).
        if (!Regex("""\[Software\\\\Wow6432Node\\\\Classes\][^\[]*#link""").containsMatchIn(text)) {
            val now = System.currentTimeMillis() / 1000
            val target = "\\Registry\\Machine\\Software\\Classes\\Wow6432Node"
            val hex = target.toByteArray(Charsets.UTF_16LE).joinToString(",") { "%02x".format(it.toInt() and 0xFF) }
            val block = "[Software\\\\Wow6432Node\\\\Classes] $now\n#link\n\"SymbolicLinkValue\"=hex(6):$hex\n"
            // Convert the existing bare key (key line + optional #time) in place; else append.
            // NB: lambda form of replace() — the (text, String) overload interprets '\' and '$' in
            // the replacement, collapsing the path's '\\'→'\' and corrupting the key (the very bug
            // whose residue we scrub above).
            val bareRe = Regex("""\[Software\\\\Wow6432Node\\\\Classes\] \d+\r?\n(#time=[0-9a-fA-F]+\r?\n)?""")
            text = if (bareRe.containsMatchIn(text)) bareRe.replace(text) { block } else text.trimEnd() + "\n\n" + block
        }
        if (text == orig) return
        systemReg.writeText(text)
        Log.i(TAG, "seeded/repaired WoW64 Classes registry symlink in ${winePrefix.name}/system.reg")
    }

    /** Register the WIC PNG metadata chunk readers (cHRM/gAMA/hIST/tEXt/tIME/bKGD) that
     *  windowscodecs' DllRegisterServer installs (regsvr.c register_metadatareaders) — absent
     *  here for the same reason as the decoders (wine.inf/regsvr32 never ran). With the decoders
     *  now resolving (see [seedWicDecoders] + [seedWow64ClassesLink]), a plugin that reads a PNG's
     *  metadata calls ComponentFactory::CreateMetadataReaderFromContainer, which enumerates
     *  CATID_WICMetadataReader, matches the container (PNG) + the chunk's byte pattern, and
     *  CoCreateInstance's the reader. Unregistered → it returns 0x80070002 and 6505Red dereferences
     *  the NULL → 0xc0000005. We seed each reader's CLSID + metadata, InprocServer32, the
     *  Containers\{PNG}\0 byte-pattern (the 4-byte chunk name at offset 4), and the
     *  CATID_WICMetadataReader Instance — in BOTH views (32-bit 6505Red resolves via Wow6432Node).
     *  Mirrors [seedWicDecoders]. */
    private fun seedWicMetadataReaders(winePrefix: File) {
        val systemReg = File(winePrefix, "system.reg")
        if (!systemReg.exists()) return
        val catid = "05af94d8-7174-4cd2-be4a-4124b80ee4b8"  // CATID_WICMetadataReader
        val png = "1b7cfaf4-713f-473c-bbcd-6137425faeaf"    // GUID_ContainerFormatPng
        val marker = "Instance\\\\{4b59afcc"                 // the tEXt reader instance = seeded
        if (systemReg.readText().contains(marker)) return
        val now = System.currentTimeMillis() / 1000
        val vendorMs = "{f0e749ca-edef-4589-a73a-ee0e626a2a2b}"  // GUID_VendorMicrosoft
        // clsid, metadata-format guid, PNG chunk name (the 4-byte match pattern)
        data class Rdr(val clsid: String, val format: String, val chunk: String)
        val readers = listOf(
            Rdr("f90b5f36-367b-402a-9dd1-bc0fd59d8f62", "9db3655b-2842-44b3-8067-12e9b375556a", "cHRM"),
            Rdr("3692ca39-e082-4350-9e1f-3704cb083cd5", "f00935a5-1d5d-4cd1-81b2-9324d7eca781", "gAMA"),
            Rdr("877a0bb7-a313-4491-87b5-2e6d0594f520", "c59a82da-db74-48a4-bd6a-b69c4931ef95", "hIST"),
            Rdr("4b59afcc-b8c3-408a-b670-89e5fab6fda7", "568d8936-c0a9-4923-905d-df2b38238fbc", "tEXt"),
            Rdr("d94edf02-efe5-4f0d-85c8-f5a68b3000b1", "6b00ae2d-e24b-460a-98b6-878bd03072fd", "tIME"),
            Rdr("0ce7a4a6-03e8-4a60-9d15-282ef32ee7da", "e14d3571-6b47-4dea-b60a-87ce0a78dfb7", "bKGD"),
        )
        val views = listOf("Software\\\\Classes\\\\CLSID", "Software\\\\Classes\\\\Wow6432Node\\\\CLSID")
        val sb = StringBuilder("\n")
        for (view in views) for (r in readers) {
            val name = "Chunk ${r.chunk} Reader"
            val patHex = r.chunk.toByteArray(Charsets.US_ASCII).joinToString(",") { "%02x".format(it.toInt() and 0xFF) }
            // CLSID key + reader metadata ("MetadataFormat" identifies it to the factory).
            sb.append("[$view\\\\{${r.clsid}}] $now\n")
            sb.append("@=\"$name\"\n")
            sb.append("\"Author\"=\"The Wine Project\"\n")
            sb.append("\"FriendlyName\"=\"$name\"\n")
            sb.append("\"Vendor\"=\"$vendorMs\"\n")
            sb.append("\"MetadataFormat\"=\"{${r.format}}\"\n")
            sb.append("\"Version\"=\"1.0.0.0\"\n")
            sb.append("\"SpecVersion\"=\"1.0.0.0\"\n")
            sb.append("\"RequiresFullStream\"=dword:00000000\n")
            sb.append("\"SupportsPadding\"=dword:00000000\n\n")
            // InprocServer32 → the shipped codec DLL.
            sb.append("[$view\\\\{${r.clsid}}\\\\InprocServer32] $now\n")
            sb.append("@=\"C:\\\\windows\\\\system32\\\\windowscodecs.dll\"\n")
            sb.append("\"ThreadingModel\"=\"Both\"\n\n")
            // Container byte-pattern: the PNG chunk name at offset 4 (mask all, data at +4).
            sb.append("[$view\\\\{${r.clsid}}\\\\Containers\\\\{$png}\\\\0] $now\n")
            sb.append("\"Position\"=dword:00000004\n")
            sb.append("\"Pattern\"=hex:$patHex\n")
            sb.append("\"Mask\"=hex:ff,ff,ff,ff\n")
            sb.append("\"DataOffset\"=dword:00000004\n\n")
            // CATID_WICMetadataReader Instance → so the enumerator finds it.
            sb.append("[$view\\\\{$catid}\\\\Instance\\\\{${r.clsid}}] $now\n")
            sb.append("@=\"$name\"\n")
            sb.append("\"CLSID\"=\"{${r.clsid}}\"\n\n")
        }
        systemReg.appendText(sb.toString())
        Log.i(TAG, "seeded WIC PNG metadata readers in ${winePrefix.name}/system.reg")
    }

    /** Register the WICImagingFactory coclasses (CLSID_WICImagingFactory / …Factory2).
     *  [seedWicDecoders] registers the decoders, but a plugin that obtains the factory via
     *  CoCreateInstance (rather than the WICCreateImagingFactory_Proxy export 6505Red used)
     *  needs the factory CLSID registered too. Unregistered → CoCreateInstance returns
     *  REGDB_E_CLASSNOTREG (0x80040154) and the plugin (The Anvil's Direct2D/DWrite/WIC editor)
     *  calls a vtable method on the NULL factory → 0xc0000005 → white editor. windowscodecs.dll
     *  serves both CLSIDs (clsfactory.c → ImagingFactory_CreateInstance), so a plain
     *  CLSID→InprocServer32 in both views is all that's needed. */
    private fun seedWicFactory(winePrefix: File) {
        val systemReg = File(winePrefix, "system.reg")
        if (!systemReg.exists()) return
        if (systemReg.readText().contains("{cacaf262-9370-4615-a13b-9f5539da4c0a}")) return
        val now = System.currentTimeMillis() / 1000
        val factories = listOf(
            "cacaf262-9370-4615-a13b-9f5539da4c0a",  // CLSID_WICImagingFactory(1)
            "317d06e8-5f24-433d-bdf7-79ce68d8abc2",  // CLSID_WICImagingFactory2
        )
        val views = listOf("Software\\\\Classes\\\\CLSID", "Software\\\\Classes\\\\Wow6432Node\\\\CLSID")
        val sb = StringBuilder("\n")
        for (view in views) for (f in factories) {
            sb.append("[$view\\\\{$f}] $now\n")
            sb.append("@=\"WIC Imaging Factory\"\n\n")
            sb.append("[$view\\\\{$f}\\\\InprocServer32] $now\n")
            sb.append("@=\"C:\\\\windows\\\\system32\\\\windowscodecs.dll\"\n")
            sb.append("\"ThreadingModel\"=\"Both\"\n\n")
        }
        systemReg.appendText(sb.toString())
        Log.i(TAG, "seeded WIC ImagingFactory CLSIDs in ${winePrefix.name}/system.reg")
    }

    /** Add the magic-byte Patterns subkey to each WIC decoder. Plugins that decode images via
     *  IWICImagingFactory::CreateDecoderFromStream (The Anvil's amp-front artwork) select a decoder
     *  by sniffing the stream's leading bytes against each decoder's registered `Patterns`
     *  (find_decoder→MatchesPattern→read_bitmap_patterns). [seedWicDecoders] only wrote
     *  ContainerFormat (used by the by-format CreateDecoder that 6505Red uses), so
     *  CreateDecoderFromStream returned COMPONENTNOTFOUND even for a literal \x89PNG stream → black.
     *  Both views. (regsvr.c png_patterns etc.) */
    private fun seedWicPatterns(winePrefix: File) {
        val systemReg = File(winePrefix, "system.reg")
        if (!systemReg.exists()) return
        if (systemReg.readText().contains("{389ea17b-5078-4cde-b6ef-25c15175c751}\\\\Patterns")) return
        val now = System.currentTimeMillis() / 1000
        // decoder clsid → its magic-byte pattern(s): leading bytes (hex), matched at position 0
        data class Dp(val clsid: String, val patterns: List<String>)
        val decoders = listOf(
            Dp("389ea17b-5078-4cde-b6ef-25c15175c751", listOf("89,50,4e,47,0d,0a,1a,0a")),                // PNG
            Dp("9456a480-e88b-43ea-9e73-0b2d9b71b1ca", listOf("ff,d8")),                                   // JPEG
            Dp("6b462062-7cbf-400d-9fdb-813dd10f2778", listOf("42,4d")),                                   // BMP
            Dp("381dda3c-9ce9-4834-a23e-1f98f8fc52be", listOf("47,49,46,38,37,61", "47,49,46,38,39,61")),  // GIF87a/89a
            Dp("b54e85d9-fe23-499f-8b88-6acea713752b", listOf("49,49,2a,00", "4d,4d,00,2a")),              // TIFF LE/BE
            Dp("c61bfcdf-2e0f-4aad-a8d7-e06bafebcdfe", listOf("00,00,01,00")),                             // ICO
        )
        val views = listOf("Software\\\\Classes\\\\CLSID", "Software\\\\Classes\\\\Wow6432Node\\\\CLSID")
        val sb = StringBuilder("\n")
        for (view in views) for (d in decoders) {
            d.patterns.forEachIndexed { i, pat ->
                val len = (pat.length + 1) / 3  // "ab,cd" (3n-1 chars) → n bytes
                val mask = (0 until len).joinToString(",") { "ff" }
                sb.append("[$view\\\\{${d.clsid}}\\\\Patterns\\\\$i] $now\n")
                sb.append("\"Position\"=dword:00000000\n")
                sb.append("\"Length\"=dword:${"%08x".format(len)}\n")
                sb.append("\"Pattern\"=hex:$pat\n")
                sb.append("\"Mask\"=hex:$mask\n")
                sb.append("\"EndOfStream\"=dword:00000000\n\n")
            }
        }
        systemReg.appendText(sb.toString())
        Log.i(TAG, "seeded WIC decoder Patterns in ${winePrefix.name}/system.reg")
    }

    /** Register the WIC pixel-format components under CATID_WICPixelFormats. IWICFormatConverter
     *  (the standard WIC→Direct2D path) calls CreateComponentInfo on the source and destination
     *  pixel formats; unregistered → FormatConverter::Initialize fails (converting a decoded PNG to
     *  32bppPBGRA for D2D), so the bitmap is never drawn — The Anvil's amp-front panel stayed black
     *  even after decoding worked. Each = a CLSID class key (BitLength/ChannelCount/
     *  NumericRepresentation/SupportsTransparency) + a CATID_WICPixelFormats Instance entry. Both
     *  views. NB: regsvr32 windowscodecs.dll (DllRegisterServer) HANGS under FEX — hand-seed only.
     *  (regsvr.c register_pixelformats / pixelformat_list.) */
    private fun seedWicPixelFormats(winePrefix: File) {
        val systemReg = File(winePrefix, "system.reg")
        if (!systemReg.exists()) return
        val catid = "2b46e70f-cda7-473e-89f6-dc9630a2390b"  // CATID_WICPixelFormats
        if (systemReg.readText().contains("$catid\\\\Instance\\\\{6fddc324-4e03-4bfe-b185-3d77768dc90f")) return
        val now = System.currentTimeMillis() / 1000
        // clsid, BitLength, ChannelCount, NumericRepresentation, SupportsTransparency (wine pixelformat_list)
        data class Pf(val clsid: String, val bl: Int, val cc: Int, val nr: Int, val st: Int)
        val formats = listOf(
            Pf("05ec7c2b-f1e6-4961-ad46-e1cc810a87d2", 16, 4, 2, 1), Pf("3cc4a650-a527-4d37-a916-3142c7ebedba", 32, 4, 2, 1),
            Pf("6fddc324-4e03-4bfe-b185-3d77768dc901", 1, 1, 1, 0),  Pf("6fddc324-4e03-4bfe-b185-3d77768dc902", 2, 1, 1, 0),
            Pf("6fddc324-4e03-4bfe-b185-3d77768dc903", 4, 1, 1, 0),  Pf("6fddc324-4e03-4bfe-b185-3d77768dc904", 8, 1, 1, 0),
            Pf("6fddc324-4e03-4bfe-b185-3d77768dc905", 1, 1, 2, 0),  Pf("6fddc324-4e03-4bfe-b185-3d77768dc906", 2, 1, 2, 0),
            Pf("6fddc324-4e03-4bfe-b185-3d77768dc907", 4, 1, 2, 0),  Pf("6fddc324-4e03-4bfe-b185-3d77768dc908", 8, 1, 2, 0),
            Pf("6fddc324-4e03-4bfe-b185-3d77768dc909", 16, 3, 2, 0), Pf("6fddc324-4e03-4bfe-b185-3d77768dc90a", 16, 3, 2, 0),
            Pf("6fddc324-4e03-4bfe-b185-3d77768dc90b", 16, 1, 2, 0), Pf("6fddc324-4e03-4bfe-b185-3d77768dc90c", 24, 3, 2, 0),
            Pf("6fddc324-4e03-4bfe-b185-3d77768dc90d", 24, 3, 2, 0), Pf("6fddc324-4e03-4bfe-b185-3d77768dc90e", 32, 3, 2, 0),
            Pf("6fddc324-4e03-4bfe-b185-3d77768dc90f", 32, 4, 2, 1), Pf("6fddc324-4e03-4bfe-b185-3d77768dc910", 32, 4, 2, 1),
            Pf("6fddc324-4e03-4bfe-b185-3d77768dc911", 32, 1, 5, 0), Pf("6fddc324-4e03-4bfe-b185-3d77768dc915", 48, 3, 2, 0),
            Pf("6fddc324-4e03-4bfe-b185-3d77768dc916", 64, 4, 2, 1), Pf("6fddc324-4e03-4bfe-b185-3d77768dc917", 64, 4, 2, 1),
            Pf("6fddc324-4e03-4bfe-b185-3d77768dc919", 128, 4, 5, 1), Pf("6fddc324-4e03-4bfe-b185-3d77768dc91a", 128, 4, 5, 1),
            Pf("6fddc324-4e03-4bfe-b185-3d77768dc91b", 128, 3, 5, 0), Pf("6fddc324-4e03-4bfe-b185-3d77768dc91c", 32, 4, 2, 0),
            Pf("6fddc324-4e03-4bfe-b185-3d77768dc91f", 64, 4, 2, 0), Pf("d98c6b95-3efe-47d6-bb25-eb1748ab0cf1", 32, 3, 2, 0),
            Pf("e3fed78f-e8db-4acf-84c1-e97f6136b327", 96, 3, 5, 0), Pf("f5c7ad2d-6a8d-43dd-a7a8-a29935261ae9", 32, 4, 2, 1),
        )
        val views = listOf("Software\\\\Classes\\\\CLSID", "Software\\\\Classes\\\\Wow6432Node\\\\CLSID")
        val sb = StringBuilder("\n")
        for (view in views) for (p in formats) {
            sb.append("[$view\\\\{${p.clsid}}] $now\n")
            sb.append("@=\"WIC Pixel Format\"\n")
            sb.append("\"Author\"=\"The Wine Project\"\n")
            sb.append("\"BitLength\"=dword:${"%08x".format(p.bl)}\n")
            sb.append("\"ChannelCount\"=dword:${"%08x".format(p.cc)}\n")
            sb.append("\"NumericRepresentation\"=dword:${"%08x".format(p.nr)}\n")
            sb.append("\"SupportsTransparency\"=dword:${"%08x".format(p.st)}\n\n")
            sb.append("[$view\\\\{$catid}\\\\Instance\\\\{${p.clsid}}] $now\n")
            sb.append("\"CLSID\"=\"{${p.clsid}}\"\n\n")
        }
        systemReg.appendText(sb.toString())
        Log.i(TAG, "seeded WIC pixel formats in ${winePrefix.name}/system.reg")
    }

    /** Symlink every PE DLL from <wineRoot>/lib/wine/aarch64-windows/ into
     *  <winePrefix>/drive_c/windows/system32/ and likewise for i386-windows
     *  → syswow64/. Wine's loader resolves `C:\windows\system32\<name>.dll`
     *  (and `C:\windows\syswow64\<name>.dll` for WoW64 / 32-bit lookups)
     *  directly to the prefix before the broader search. Without this,
     *  explicit-path lookups (load_arm64ec_module → libarm64ecfex.dll,
     *  wineboot → various builtins, 32-bit ntdll.dll for WoW64) all fail. */
    private fun seedSystem32(wineRoot: File, winePrefix: File) {
        for ((archDir, prefixDir) in listOf(
            "lib/wine/aarch64-windows" to "drive_c/windows/system32",
            "lib/wine/i386-windows"    to "drive_c/windows/syswow64",
        )) {
            val winSrcDir = File(wineRoot, archDir)
            val sys = File(winePrefix, prefixDir)
            sys.mkdirs()
            val files = winSrcDir.list() ?: emptyArray()
            var seeded = 0
            for (name in files) {
                val target = File(winSrcDir, name)
                val link = File(sys, name)
                unlinkIfExists(link)
                try {
                    Os.symlink(target.absolutePath, link.absolutePath)
                    seeded++
                } catch (_: ErrnoException) {}
            }
            Log.i(TAG, "seeded $seeded PE files into $prefixDir")
        }
    }

    /** Drop Microsoft.Windows.Common-Controls 6.0 SxS manifests into the
     *  wineprefix's winsxs/Manifests/ directory so plugins that declare a v6
     *  dependency can satisfy their activation context. See master branch's
     *  history for the painful debugging that converged on this exact
     *  filename + XML version.
     *
     *  Also seed each manifest's matching ASSEMBLY directory under
     *  winsxs/<name-without-.manifest>/ with a comctl32.dll pointing at
     *  the corresponding wine system DLL. Otherwise wine's SxS resolver
     *  hands back the assembly path (e.g. winsxs/x86_…_none_deadbeef/
     *  comctl32.dll) and then fails the actual file-open with
     *  STATUS_DLL_NOT_FOUND — that's task #140. The assembly entry can
     *  be a symlink; wine's loader follows it. */
    fun seedCommonControlsManifests(winePrefix: File) {
        // Lowercase "manifests" — wine ntdll has the path string compiled as
        // "\winsxs\manifests" verbatim. Linux fs is case-sensitive.
        val winsxsDir = File(winePrefix, "drive_c/windows/winsxs")
        val manifestsDir = File(winsxsDir, "manifests").apply { mkdirs() }
        manifestsDir.setReadable(true, false)
        manifestsDir.setExecutable(true, false)
        // Cleanup stale lowercase filenames from earlier iterations.
        manifestsDir.listFiles { f ->
            f.name.startsWith("amd64_microsoft.windows.common-controls") ||
            f.name.startsWith("x86_microsoft.windows.common-controls")
        }?.forEach { it.delete() }
        // Triple: (arch, manifest filename, where to point the assembly's
        // comctl32.dll). amd64 manifests serve 64-bit code → system32 copy;
        // x86 manifests serve 32-bit code → syswow64 copy.
        val variants = listOf(
            Triple(
                "amd64",
                "amd64_Microsoft.Windows.Common-Controls_6595b64144ccf1df_6.0.2600.2982_none_deadbeef",
                "../../system32/comctl32.dll",
            ),
            Triple(
                "x86",
                "x86_Microsoft.Windows.Common-Controls_6595b64144ccf1df_6.0.2600.2982_none_deadbeef",
                "../../syswow64/comctl32.dll",
            ),
        )
        for ((arch, baseName, assemblyTarget) in variants) {
            // The manifest XML itself.
            val manifestFile = File(manifestsDir, "$baseName.manifest")
            val body = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<assembly xmlns="urn:schemas-microsoft-com:asm.v1" manifestVersion="1.0">
    <assemblyIdentity type="win32" name="Microsoft.Windows.Common-Controls" version="6.0.2600.2982" processorArchitecture="$arch" publicKeyToken="6595b64144ccf1df" language="*" />
    <file name="comctl32.dll" />
</assembly>
"""
            manifestFile.writeText(body)
            manifestFile.setReadable(true, false)

            // The corresponding assembly directory must contain a real
            // comctl32.dll file the SxS resolver can open. We point a
            // symlink at the existing system32/syswow64 copy so we don't
            // duplicate bytes.
            val assemblyDir = File(winsxsDir, baseName).apply { mkdirs() }
            assemblyDir.setReadable(true, false)
            assemblyDir.setExecutable(true, false)
            val assemblyDll = File(assemblyDir, "comctl32.dll")
            if (assemblyDll.exists() || java.nio.file.Files.isSymbolicLink(assemblyDll.toPath())) {
                try { java.nio.file.Files.delete(assemblyDll.toPath()) } catch (_: Exception) {}
            }
            try {
                Os.symlink(assemblyTarget, assemblyDll.absolutePath)
            } catch (e: ErrnoException) {
                Log.w(TAG, "seedCommonControlsManifests: symlink $assemblyDll failed: ${e.message}")
            }
        }
    }

    /** Tell wine to report Win7 (6.1 SP1, build 7601) instead of its default
     *  Win10. Some plugins (e.g. X50II_x64) probe the Windows version, take
     *  the modern branch, and call WinRT factories like
     *  Windows.UI.ViewManagement.UIViewSettings. Wine has no WinRT, so the
     *  factory returns NULL, the plugin doesn't check, and effEditOpen
     *  segfaults on a null-pointer write. Win7 mode steers them onto the
     *  legacy GetDpiForMonitor / SetProcessDPIAware path that wine handles
     *  fine. Idempotent — appends [Software\\Wine] with Version=win7 if not
     *  already present in user.reg. */
    /** Seed PATH, ComSpec, PATHEXT, TEMP, TMP into system.reg's
     *  Session Manager\Environment key. Without these, Electron-based apps
     *  (IK Multimedia Product Manager, Native Access, etc.) fail at first
     *  launch — Node's libuv resolves cmd.exe via the Windows-side PATH env
     *  var when spawnSync is called from JS; with no PATH, lookup returns
     *  ENOENT and the JS code throws "spawnSync cmd.exe ENOENT" before any
     *  UI shows.
     *
     *  VST plugins don't typically spawn child processes, so they never hit
     *  this — which is why the gap stayed hidden until executable hosting
     *  landed. Idempotent via the v1 marker. */
    fun seedDefaultEnvironment(winePrefix: File) {
        val systemReg = File(winePrefix, "system.reg")
        if (!systemReg.exists()) return
        val marker = "vstpoc-default-env-v1"
        val text = systemReg.readText()
        if (text.contains(marker)) return
        val body = """

#$marker
[System\\CurrentControlSet\\Control\\Session Manager\\Environment]
"ComSpec"="C:\\windows\\system32\\cmd.exe"
"Path"=str(2):"C:\\windows\\system32;C:\\windows;C:\\windows\\System32\\Wbem"
"PATHEXT"=".COM;.EXE;.BAT;.CMD;.VBS;.VBE;.JS;.JSE;.WSF;.WSH;.MSC"
"TEMP"=str(2):"C:\\windows\\temp"
"TMP"=str(2):"C:\\windows\\temp"
"OS"="Windows_NT"
"windir"=str(2):"C:\\windows"

"""
        systemReg.appendText(body)
        Log.i(TAG, "seeded default Session Manager\\Environment in ${systemReg.absolutePath}")
    }

    fun seedWindowsVersion(winePrefix: File) {
        val userReg = File(winePrefix, "user.reg")
        // STRIP any existing `Software\Wine\Version=winNN` entry. Wine's
        // ntdll/version.c:482 hardcodes the build number for each named
        // version (e.g. win11 → 10.0.22000 RTM). When that key is set, wine
        // IGNORES our Software\Microsoft\Windows NT\CurrentVersion seed
        // (which has the more accurate build 22621 for Win11 22H2). Modern
        // Inno-Setup installers like TONEX 1.12 check
        // dwBuildNumber >= 22621 via GetVersionExW; with the hardcoded
        // 22000 they reject the OS as "wrong Windows version".
        //
        // Removing the key entirely makes wine fall through to its registry-
        // read fallback (get_nt_registry_version), which reads our
        // CurrentMajor/Minor/BuildNumber values directly. Result: GetVersionEx
        // returns 10.0.22621 — what every modern installer expects.
        if (userReg.exists()) {
            val text = userReg.readText()
            val versionLines = text.lines().filter {
                it.trim().matches(Regex("^\"Version\"=\"win\\w+\"$"))
            }
            if (versionLines.isNotEmpty()) {
                val cleaned = text.lines()
                    .filterNot { it.trim().matches(Regex("^\"Version\"=\"win\\w+\"$")) }
                    .joinToString("\n")
                userReg.writeText(cleaned)
                Log.i(TAG, "stripped Software\\Wine\\Version (was: $versionLines) " +
                           "so wine reads registry block instead of hardcoded build")
            }
        }

        /* Wine's Software\Wine\Version setting tells wine WHICH Windows
         * version to spoof, but it does NOT auto-populate the
         * Software\Microsoft\Windows NT\CurrentVersion keys that many
         * installers query directly (instead of GetVersionExW). On a
         * vanilla prefix those keys are empty; modern installers (TONEX,
         * Native Access, recent AmpliTube) probe ProductName /
         * CurrentMajorVersionNumber and reject the install if blank or
         * if the value doesn't reflect Windows 10+. Write the canonical
         * Win10 22H2 (build 19045) values to system.reg so version
         * checks pass. */
        val systemReg = File(winePrefix, "system.reg")
        if (!systemReg.exists()) return
        val sysText = systemReg.readText()
        if (sysText.contains("vstpoc-win11-currentversion-v2")) return
        /* Use wine's internal `hex(4):` format for dword values instead of
         * the plain `dword:` form. wineserver's reg parser strips unknown
         * dword entries during the load/save round-trip (we observed
         * CurrentMajorVersionNumber + CurrentMinorVersionNumber going
         * missing after the first wine launch even though ProductName /
         * EditionID etc. survived). The hex(4) form is what wineserver
         * itself writes out, so the round-trip preserves it.
         *
         * Win10 build 19045 = 0x4A65. Little-endian dword: 65,4a,00,00. */
        /* Use wine's internal `hex(4):` format for dword values instead of
         * the plain `dword:` form. wineserver's reg parser strips unknown
         * dword entries during the load/save round-trip; the hex(4) form
         * is what wineserver itself writes out, so the round-trip
         * preserves it. Win10 build 19045 = 0x4A65. */
        /* The version block MUST be written to BOTH the 64-bit view above AND the
         * 32-bit Wow6432Node view below. InstallShield InstallScript MSI engines
         * (e.g. PACE's iLok "License Support") run 32-bit and read
         * CurrentMajorVersionNumber + CurrentVersion from
         * Wow6432Node\Microsoft\Windows NT\CurrentVersion to decide if the OS is
         * Win10+ (SHA256-capable). On a minimal Android prefix that 32-bit view is
         * empty (full wineboot, which mirrors it, never runs), so the check reads
         * NOT_FOUND and shows "Installs on Windows 7 require SHA256 support" and
         * aborts. Seeding the Wow6432Node view clears it. */
        val sysBody = """

#vstpoc-win11-currentversion-v2
[Software\\Microsoft\\Windows NT\\CurrentVersion]
"ProductName"="Windows 11 Pro"
"CurrentVersion"="10.0"
"CurrentMajorVersionNumber"=hex(4):0a,00,00,00
"CurrentMinorVersionNumber"=hex(4):00,00,00,00
"CurrentBuild"="22621"
"CurrentBuildNumber"="22621"
"UBR"=hex(4):ce,07,00,00
"BuildLab"="22621.ni_release.220506-1250"
"BuildLabEx"="22621.1.amd64fre.ni_release.220506-1250"
"EditionID"="Professional"
"InstallationType"="Client"
"ProductId"="00000-00000-00000-00000"
"ReleaseId"="2009"
"DisplayVersion"="22H2"
"SoftwareType"="System"
"PathName"="C:\\\\windows"
"SystemRoot"="C:\\\\windows"

[Software\\Wow6432Node\\Microsoft\\Windows NT\\CurrentVersion]
"ProductName"="Windows 11 Pro"
"CurrentVersion"="10.0"
"CurrentMajorVersionNumber"=hex(4):0a,00,00,00
"CurrentMinorVersionNumber"=hex(4):00,00,00,00
"CurrentBuild"="22621"
"CurrentBuildNumber"="22621"
"UBR"=hex(4):ce,07,00,00
"BuildLab"="22621.ni_release.220506-1250"
"BuildLabEx"="22621.1.amd64fre.ni_release.220506-1250"
"EditionID"="Professional"
"InstallationType"="Client"
"ProductId"="00000-00000-00000-00000"
"ReleaseId"="2009"
"DisplayVersion"="22H2"
"SoftwareType"="System"
"PathName"="C:\\\\windows"
"SystemRoot"="C:\\\\windows"

#vstpoc-amd64-arch-v1
[System\\CurrentControlSet\\Control\\Session Manager\\Environment]
"PROCESSOR_ARCHITECTURE"="AMD64"
"PROCESSOR_IDENTIFIER"="Intel64 Family 6 Model 158 Stepping 9, GenuineIntel"
"PROCESSOR_LEVEL"="6"
"PROCESSOR_REVISION"="9e09"

"""
        systemReg.appendText(sysBody)
        Log.i(TAG, "seeded Windows NT CurrentVersion (Win10 22H2/19045) in ${systemReg.absolutePath}")
    }

    /** Disable wine's Direct3D DLLs so GPU-rendering plugins fall back to
     *  GDI (or fail to load with a clear error) instead of crashing.
     *
     *  Background: AmpCraft and similar JUCE-7-era plugins create a D3D11
     *  device for UI rendering. wined3d (wine's D3D→GL translator) tries
     *  to init an OpenGL context, but our X server doesn't implement GLX
     *  and our wine build has no Vulkan support either, so
     *  wined3d_adapter_gl_init returns a NULL adapter. The plugin doesn't
     *  null-check and SIGSEGVs reading address 0x0 — the Windows-style
     *  crash dialog appears with no editor.
     *
     *  Setting DllOverrides "d3d11"/"d3d10"/"d3d9"/"d3d8"/"d3dcompiler_*"
     *  to empty string makes LoadLibrary("d3d11.dll") fail cleanly with
     *  ERROR_MOD_NOT_FOUND. Plugins that detect this and have a fallback
     *  path (most JUCE plugins) will use GDI. Plugins that hard-require
     *  D3D will fail to load — that's still better than a crash. */
    /** Disable winemenubuilder.exe so installer "Create shortcuts" steps
     *  don't hang trying to write .desktop files to /data/.local — that
     *  path doesn't exist (and we can't create it) under untrusted_app_27
     *  SELinux. Wine launches menubuilder for every shortcut creation
     *  call from InnoSetup/NSIS; without this override it spins up,
     *  fails to write each icon/.desktop file, then never exits cleanly,
     *  leaving the installer waiting on its child process.
     *
     *  Empty-string override = "this DLL/.exe is not available". Wine's
     *  CreateProcess returns failure cleanly; installers treat the
     *  shortcut creation as best-effort and proceed.
     *
     *  Idempotent via the v1 marker. Per-prefix because installer
     *  templates clone from base + may also need this re-applied. */
    fun seedDisableMenubuilder(winePrefix: File) {
        val userReg = File(winePrefix, "user.reg")
        if (!userReg.exists()) return
        val marker = "vstpoc-disable-menubuilder-v1"
        val text = userReg.readText()
        if (text.contains(marker)) return
        val body = """

#$marker
[Software\\Wine\\DllOverrides]
"winemenubuilder.exe"=""

"""
        userReg.appendText(body)
        Log.i(TAG, "seeded DllOverrides disable-menubuilder in ${userReg.absolutePath}")
    }

    fun seedDisableDirect3D(winePrefix: File) {
        val userReg = File(winePrefix, "user.reg")
        if (!userReg.exists()) return
        val text = userReg.readText()
        // v7 — wine was rebuilt with --with-vulkan and DXVK 2.5.3 x64 DLLs
        // are now installed into system32 by installDxvk(). DllOverrides
        // point d3d9/d3d10core/d3d11/dxgi at "native,builtin" so wine
        // prefers DXVK's DLLs (native = installed in system32) but falls
        // back to its own builtins if DXVK fails to load. wined3d stays
        // builtin since DXVK's d3d9.dll doesn't replace d3d8/d3d10 and
        // wine's d3d8 still routes through wined3d. d3dcompiler_* stays
        // builtin (it's just shader compilation, not GL-bound).
        val marker = "vstpoc-d3d-overrides-v7"
        if (text.contains(marker)) return
        val body = """

#$marker
[Software\\Wine\\DllOverrides]
"d3d8"="builtin"
"d3d9"="native,builtin"
"d3d10"="native,builtin"
"d3d10_1"="native,builtin"
"d3d10core"="native,builtin"
"d3d11"="native,builtin"
"d3d12"="builtin"
"d3d12core"="builtin"
"d3dcompiler_33"="builtin"
"d3dcompiler_34"="builtin"
"d3dcompiler_35"="builtin"
"d3dcompiler_36"="builtin"
"d3dcompiler_37"="builtin"
"d3dcompiler_38"="builtin"
"d3dcompiler_39"="builtin"
"d3dcompiler_40"="builtin"
"d3dcompiler_41"="builtin"
"d3dcompiler_42"="builtin"
"d3dcompiler_43"="builtin"
"d3dcompiler_46"="builtin"
"d3dcompiler_47"="builtin"
"wined3d"="builtin"
"dxgi"="native,builtin"

"""
        userReg.appendText(body)
        Log.i(TAG, "seeded DllOverrides v2 (d3d* disabled, dxgi=builtin) in ${userReg.absolutePath}")
    }

    /** Copy bundled uihost_stub_{x64,x86}.dll from APK assets into the
     *  prefix's system32 / syswow64 and register CLSID_UIHostNoLaunch
     *  in HKCR (= system.reg [Software\\Classes\\CLSID\\…]) so plugins
     *  that CoCreateInstance Windows' touch-keyboard host get a no-op
     *  ITipInvocation back instead of NULL.
     *
     *  Background: X50II_x64 (and likely other modern-Windows-shell
     *  plugins) calls CoCreateInstance(CLSID_UIHostNoLaunch, ...) in
     *  effEditOpen and doesn't check the HRESULT. Wine returns
     *  REGDB_E_CLASSNOTREG and leaves the out-pointer NULL, the plugin
     *  dereferences it, the editor thread page-faults, WineDbg attaches
     *  and the editor never appears. The stub DLL (built by
     *  scripts/build-uihost-stub.sh) implements IClassFactory →
     *  ITipInvocation::Toggle() = S_OK so the call chain completes.
     *  Idempotent. */
    /** Copy DXVK's prebuilt d3d9/d3d10core/d3d11/dxgi DLLs from APK assets
     *  into the wineprefix's system32. DXVK translates Direct3D 9/10/11
     *  calls to Vulkan, sidestepping wine's wined3d which is desktop-GL-
     *  only (and our wine has --without-opengl in practice since the X
     *  server's GLX scaffolding isn't a real GL implementation). Android
     *  has libvulkan.so natively; wine was rebuilt with --with-vulkan so
     *  winevulkan.so initialises successfully against it.
     *
     *  DllOverrides in seedDisableDirect3D's v7 marker point d3d11/d3d10/
     *  d3d9/dxgi at "native" → wine prefers these DXVK DLLs over its own
     *  builtin (wined3d-backed) versions. */
    fun installDxvk(ctx: Context, winePrefix: File) {
        val dlls = listOf("d3d9.dll", "d3d10core.dll", "d3d11.dll", "dxgi.dll")
        val sys32 = File(winePrefix, "drive_c/windows/system32")
        sys32.mkdirs()
        // No skip-if-marker logic: WineSetup.seedSystem32 runs on every
        // Play press and recreates wine-builtin symlinks in system32,
        // which clobbers DXVK. We must reinstall every play so the
        // bytes are the DXVK ones, not wine's wined3d-backed builtins.
        // Cost is ~12 MB of copies from assets — negligible vs the
        // full wine startup time.
        for (dll in dlls) {
            try {
                val dst = File(sys32, dll)
                // The wineprefix's system32 already has SYMLINKS to wine's
                // own builtin d3d11.dll/dxgi.dll/etc. We need to replace
                // them with regular files containing DXVK's bytes — the
                // dst.exists() check returns true for symlinks AND a write
                // through the symlink would target wine's read-only install
                // directory. unlinkIfExists() removes the symlink first.
                unlinkIfExists(dst)
                ctx.assets.open("dxvk/x64/$dll").use { input ->
                    dst.outputStream().use { out -> input.copyTo(out) }
                }
                Log.i(TAG, "installed DXVK $dll → ${dst.absolutePath} (${dst.length()} bytes)")
            } catch (e: Exception) {
                Log.w(TAG, "installDxvk: failed to copy $dll: ${e.message}")
            }
        }
    }

    fun installUiHostStub(ctx: Context, winePrefix: File) {
        val mappings = listOf(
            "uihost_stub_x64.dll" to "drive_c/windows/system32",
            "uihost_stub_x86.dll" to "drive_c/windows/syswow64",
        )
        for ((asset, prefixDir) in mappings) {
            try {
                val dst = File(winePrefix, "$prefixDir/uihost_stub.dll")
                dst.parentFile?.mkdirs()
                // Always overwrite — the bundled .dll in APK assets is the
                // source of truth, and we evolve its export table (added
                // CLSID_VirtualDesktopManager support after the initial
                // ITipInvocation-only release). The skip-if-exists logic
                // we had before left old stubs in place on existing
                // wineprefix clones, defeating the registry pattern we
                // bumped to v2.
                ctx.assets.open(asset).use { input ->
                    dst.outputStream().use { out -> input.copyTo(out) }
                }
                Log.i(TAG, "installed $asset → ${dst.absolutePath} (${dst.length()} bytes)")
            } catch (e: Exception) {
                Log.w(TAG, "installUiHostStub: failed to copy $asset: ${e.message}")
            }
        }

        // Registry entries: HKCR\CLSID\{4ce576fa-...} → InprocHandler32 →
        // c:\windows\system32\uihost_stub.dll. Wine's WoW64 redirector
        // rewrites that to syswow64 for 32-bit callers automatically.
        // The marker detects the *new* InprocHandler32 format — earlier
        // builds wrote LocalServer32 which wine tried to exec as an .exe
        // and the call returned NULL. If the old marker is present we
        // overwrite with the new format.
        val systemReg = File(winePrefix, "system.reg")
        if (!systemReg.exists()) return
        // Marker keys on the threading model: "Apartment" required cross-
        // apartment marshaling that needs RpcSs — which our minimal
        // wineboot doesn't run, so CoCreateInstance failed with E_NOINTERFACE
        // and the plugin still crashed. "Both" lets the factory be used
        // directly from any thread, no marshal needed.
        val newMarker = "ThreadingModel\"=\"Both\""
        // v2 marker: also includes CLSID_VirtualDesktopManager registration.
        // Bumped so prefixes seeded by the previous build pick this up.
        val v2Marker = "vstpoc-com-stubs-v2"
        val existing = systemReg.readText()
        if (existing.contains(v2Marker)) return
        // Plugins (X50II in particular) call CoCreateInstance with
        // CLSCTX = INPROC_HANDLER | LOCAL_SERVER (0x6) — they do NOT
        // request INPROC_SERVER (0x1). So InprocServer32 alone is
        // ignored. We register InprocHandler32 as our primary entry
        // since wine treats the handler as a full in-process server
        // when no real out-of-process server exists. InprocServer32
        // stays as a fallback for callers that include CLSCTX_INPROC_SERVER.
        // (LocalServer32 deliberately omitted: it would point at our
        // DLL, wine would try to exec it as an .exe, fail, then leave
        // the call NULL — the very bug we are fixing.)
        val body = """

#$v2Marker
[Software\\Classes\\CLSID\\{4ce576fa-83dc-4f88-951c-9d0782b4e376}]
@="UIHostNoLaunch"

[Software\\Classes\\CLSID\\{4ce576fa-83dc-4f88-951c-9d0782b4e376}\\InprocHandler32]
@="C:\\windows\\system32\\uihost_stub.dll"
"ThreadingModel"="Both"

[Software\\Classes\\CLSID\\{4ce576fa-83dc-4f88-951c-9d0782b4e376}\\InprocServer32]
@="C:\\windows\\system32\\uihost_stub.dll"
"ThreadingModel"="Both"

[Software\\Classes\\Interface\\{37c994e7-432b-4834-a2f7-dce1f13b834b}]
@="ITipInvocation"

; AmpCraft (and likely other JUCE-7 plugins) calls
; CoCreateInstance(CLSID_VirtualDesktopManager, ...) to detect which
; Windows virtual desktop its top-level window belongs to. Wine has no
; twinapi.dll; without registration, CoCreateInstance returns
; CLASS_E_CLASSNOTREG (0x80040154), the plugin doesn't check, derefs
; the NULL out-pointer at vtable offset 0x10 (IUnknown::Release slot)
; and SIGSEGV's a few seconds after the editor opens.
;
; Register the CLSID against our existing uihost_stub.dll. The stub
; returns S_OK from DllGetClassObject with a generic IClassFactory.
; CreateInstance for IID_IVirtualDesktopManager will return E_NOINTERFACE
; (the stub only implements ITipInvocation), but the plugin gets back a
; proper failure HRESULT instead of a stale NULL pointer that bypasses
; its check. A handful of plugins crash anyway because they don't check
; HRESULT — TODO: extend uihost_stub.dll with a real IVirtualDesktopManager
; that returns sensible defaults (IsWindowOnCurrentVirtualDesktop=TRUE,
; GetWindowDesktopId=zero-GUID).
[Software\\Classes\\CLSID\\{aa509086-5ca9-4c25-8f95-589d3c07b48a}]
@="VirtualDesktopManager"

[Software\\Classes\\CLSID\\{aa509086-5ca9-4c25-8f95-589d3c07b48a}\\InprocHandler32]
@="C:\\windows\\system32\\uihost_stub.dll"
"ThreadingModel"="Both"

[Software\\Classes\\CLSID\\{aa509086-5ca9-4c25-8f95-589d3c07b48a}\\InprocServer32]
@="C:\\windows\\system32\\uihost_stub.dll"
"ThreadingModel"="Both"

[Software\\Classes\\Interface\\{a5cd92ff-29be-454c-8d04-d82879fb3f1b}]
@="IVirtualDesktopManager"

"""
        systemReg.appendText(body)
        Log.i(TAG, "seeded CLSID_UIHostNoLaunch + VirtualDesktopManager in ${systemReg.absolutePath}")
    }

    /** Register the WinRT runtime classes that wine ships in windows.ui.dll
     *  but our minimal wineboot doesn't auto-register. RoGetActivationFactory
     *  looks the class up in HKLM\Software\Microsoft\WindowsRuntime\
     *  ActivatableClassId\<classname> for a DllPath, then LoadLibrary's that
     *  DLL and calls DllGetActivationFactory. Without the registry entry the
     *  whole call fails with "Failed to find library" (observed with X50II,
     *  which then dereferences the NULL and crashes effEditOpen).
     *  Seeded into system.reg under [Software\\Microsoft\\WindowsRuntime\\
     *  ActivatableClassId\\<class>] (HKLM root is implicit in system.reg).
     *  Idempotent. */
    fun seedActivatableClasses(winePrefix: File) {
        val systemReg = File(winePrefix, "system.reg")
        if (!systemReg.exists()) return
        val text = systemReg.readText()
        val marker = "[Software\\\\Microsoft\\\\WindowsRuntime\\\\ActivatableClassId\\\\Windows.UI.ViewManagement.UIViewSettings]"
        if (text.contains(marker)) return
        // Threading=0 (MTA) is what wine's windows.ui.dll declares for its
        // UIViewSettings stub; TrustLevel=0 (BaseTrust) matches.
        val body = """

$marker
"DllPath"="C:\\windows\\system32\\windows.ui.dll"
"Threading"=dword:00000000
"TrustLevel"=dword:00000000

[Software\\Microsoft\\WindowsRuntime\\ActivatableClassId\\Windows.UI.ViewManagement.UISettings]
"DllPath"="C:\\windows\\system32\\windows.ui.dll"
"Threading"=dword:00000000
"TrustLevel"=dword:00000000

[Software\\Microsoft\\WindowsRuntime\\ActivatableClassId\\Windows.UI.ViewManagement.InputPane]
"DllPath"="C:\\windows\\system32\\windows.ui.dll"
"Threading"=dword:00000000
"TrustLevel"=dword:00000000

"""
        systemReg.appendText(body)
        Log.i(TAG, "seeded WinRT ActivatableClassId entries in ${systemReg.absolutePath}")
    }

    /** Public entry point for MainActivity to call after wineboot has created
     *  user.reg. Force virtual-desktop mode so wine's winex11.drv creates a
     *  real X11 window for the plugin editor. */
    /** Run `wine wineboot.exe --update` once against the base wineprefix
     *  to trigger wine.inf's RegisterDllsSection. Without this step the
     *  prefix's `system.reg` ends up with ZERO `[HKCR\Interface\{IID}\
     *  ProxyStubClsid32]` entries — so `CoMarshalInterface` returns
     *  E_NOINTERFACE for any non-IUnknown interface, and any plugin that
     *  uses RegisterDragDrop or activates a WinRT class never finishes
     *  showing its popup/menu/dropdown.
     *
     *  Gated on `<prefix>/.vstpoc-wineboot-update-v2`. Skips if present.
     *  Blocks the caller (wine subprocess + 120 s timeout) — call from
     *  a background thread, NOT the UI thread. Returns true on a clean
     *  exit (0); false on any failure (the per-prefix marker is not
     *  created on failure, so the next launch retries). */
    fun runWinebootUpdateOnce(ctx: Context, setup: Setup): Boolean {
        val marker = File(setup.winePrefix, ".vstpoc-wineboot-update-v2")
        if (marker.exists()) {
            Log.i(TAG, "runWinebootUpdateOnce: marker present, skip")
            return true
        }
        if (!setup.winePrefix.exists()) {
            Log.w(TAG, "runWinebootUpdateOnce: prefix missing at ${setup.winePrefix.absolutePath}; skip")
            return false
        }
        val wineBinary = File(setup.wineRoot, "bin/wine").absolutePath
        val wineserverBinary = File(setup.wineRoot, "bin/wineserver").absolutePath
        val wineDllPath = File(setup.wineRoot, "lib/wine/aarch64-windows").absolutePath
        val nativeLibDir = ctx.applicationInfo.nativeLibraryDir.orEmpty()
        val cacheDir = ctx.cacheDir.absolutePath

        Log.i(TAG, "runWinebootUpdateOnce: launching wineboot --update against ${setup.winePrefix.absolutePath}")
        val started = System.currentTimeMillis()
        val rc = try {
            com.varcain.vsthost.NativeBridge.nativeRunWineboot(
                prefixPath        = setup.winePrefix.absolutePath,
                wineBinary        = wineBinary,
                wineserverBinary  = wineserverBinary,
                wineDllPath       = wineDllPath,
                nativeLibDir      = nativeLibDir,
                cacheDir          = cacheDir,
                timeoutSec        = 180,
            )
        } catch (e: Throwable) {
            Log.e(TAG, "runWinebootUpdateOnce: JNI threw", e)
            return false
        }
        val took = System.currentTimeMillis() - started
        Log.i(TAG, "runWinebootUpdateOnce: rc=$rc in ${took}ms")
        if (rc != 0) {
            Log.w(TAG, "runWinebootUpdateOnce: wineboot returned $rc; not creating marker (will retry next launch)")
            return false
        }
        runCatching { marker.writeText("vstpoc-wineboot-update-v2\n") }
            .onFailure { Log.w(TAG, "runWinebootUpdateOnce: failed to write marker: ${it.message}") }
        return true
    }

    fun applyVirtualDesktopRegistry(ctx: Context) {
        val winePrefix = File(ctx.filesDir, "wineprefix")
        // seedFontSubstitutes needs system.reg to exist — wineboot writes
        // it on first launch, so the first WineSetup.ensure call no-ops it.
        // Call again here (post-first-boot from MainActivity) to land the
        // mappings before the next plugin loads.
        seedFontSubstitutes(winePrefix)
        seedWindowsVersion(winePrefix)
        seedDisableDirect3D(winePrefix)
        seedDisableMenubuilder(winePrefix)
        seedActivatableClasses(winePrefix)
        installUiHostStub(ctx, winePrefix)
        val userReg = File(winePrefix, "user.reg")
        if (!userReg.exists()) {
            Log.w(TAG, "user.reg missing at ${userReg.absolutePath}; skipping virtual-desktop registry")
            return
        }
        val existing = userReg.readText()
        val explorerKey = "[Software\\\\Wine\\\\Explorer]"
        val desktopsKey = "[Software\\\\Wine\\\\Explorer\\\\Desktops]"
        if (existing.contains(explorerKey) && existing.contains(desktopsKey)) {
            return
        }
        val append = """

$explorerKey
"Desktop"="vstpoc"

$desktopsKey
"vstpoc"="4096x2160"

"""
        userReg.appendText(append)
        Log.i(TAG, "appended virtual-desktop registry to ${userReg.absolutePath}")
    }

    private fun unlinkIfExists(f: File) {
        try {
            // lstat throws ENOENT if it doesn't exist; otherwise we have
            // something to remove. File.delete() does unlink(2) underneath;
            // for symlinks it removes the link, not the target.
            Os.lstat(f.absolutePath)
            f.delete()
        } catch (_: ErrnoException) {
            // doesn't exist; nothing to do.
        }
    }
}
