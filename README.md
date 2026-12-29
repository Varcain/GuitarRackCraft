# Guitar RackCraft

[![CI](https://github.com/Varcain/GuitarRackCraft/actions/workflows/ci.yml/badge.svg)](https://github.com/Varcain/GuitarRackCraft/actions/workflows/ci.yml)

A real-time guitar effects processor for Android. Hosts 120+ LV2 audio plugins in a chainable rack interface with low-latency audio via Oboe and native plugin UIs rendered through a custom X11/EGL emulation layer.

It also includes **experimental** support for hosting Windows VST2/VST3 plugins (x86/x64) directly on-device via Wine + FEX emulation (see [Windows VST plugins](#windows-vst-plugins)).

![Screenshot](screenshot.png)

## Features

- Chain multiple LV2 plugins with drag-and-drop reordering
- Real-time audio processing with low-latency Oboe I/O
- Native X11 plugin UIs rendered on Android via custom X11 server + EGL
- Host Windows VST2/VST3 plugins (x86/x64) via Wine + FEX emulation - see [Windows VST plugins](#windows-vst-plugins)
- Neural amp modeling (NAM, AIDA-X)
- Play along with up to 8 tracks (backing tracks, guitar DIs, recordings): each played dry, as recorded or through the effects chain (reamping), with volume, pan, offset, loop and saved sessions; export the mix as WAV or FLAC
- Audio recording (raw input + processed output)
- Scrollable metronome with tap tempo, beat accents and independent volume. Press **Start** for a standalone click or expand the panel and select **Start with Play or Record** to wait silently. While enabled, the click follows the timeline beat grid on **Play** or **Record** and goes silent when both playback and recording stop. It waits for the next **Play** or **Record**. Use **Start now** to practice while paused or **Stop** to disable the click. The click stays out of recordings and exports. Presets and app startup restore the tempo, meter, accents, volume, visibility and play state. A standalone click resumes immediately. A click saved while waiting, playing along or recording waits silently for **Play** or **Record** when restored with the transport stopped. Turning off **Show metronome** in the rack’s ⋮ menu stops it.
- Named presets, recording presets (including dry takes) and recovery presets save the rack and metronome together.

## Requirements

- Android 8.0+ (API 26), arm64-v8a
- JDK 17
- Android SDK (API 35, NDK 27.2.12479018, CMake 3.22.1)
- System packages: `ninja-build meson python3 python3-mako python3-numpy libboost-dev pkg-config autoconf automake libtool gettext patch cmake flex bison ocaml ocamlbuild ocaml-findlib libnum-ocaml-dev`
- Faust with the `cpp` and `ocpp` backends and `-lazyselect` support for Racktifier. CI uses Faust 2.95.5.

If your distribution ships an older Faust, install the same release as CI before configuring the native build. The script needs curl, CMake, Ninja and a C++17 compiler.

```bash
scripts/ci/install-faust.sh "$HOME/.local/opt/faust"
export PATH="$HOME/.local/opt/faust/bin:$PATH"
./build.sh check
```

`./build.sh check` verifies the host tools on `PATH` and the pinned NDK. On a fresh checkout, follow the [build steps](#build) below. The full build applies the submodule patches before configuring CMake.

If you already configured the native build with an older Faust, CMake remembers its path. After exporting the new `PATH`, refresh the submodules and patches, clear the cached compiler path, and rebuild.

```bash
./build.sh patch
cmake --preset android-arm64 -S cmake -UFAUST -DX11_ONLY=OFF
./build.sh native
```

## Build

```bash
# Initialize submodules
git submodule update --init --recursive

# Build native libraries (./build.sh help lists the steps, e.g.
# ./build.sh native neuralrack_done to rebuild and restage one plugin)
./build.sh

# Build and install debug APK
./run.sh debug

# Build release APK + AAB
./run.sh release

# Build Play Store AAB with asset packs
./run.sh playstore
```

### Build flavors

| Flavor | Description |
|--------|-------------|
| **full** | All plugins bundled in a single APK |
| **playstore** | Plugins split into asset packs (gxplugins, neural, brummer) for Play Store delivery |

### Adding a plugin

See [docs/adding-a-plugin.md](docs/adding-a-plugin.md).

## Architecture

- **Kotlin/Compose** - Android UI layer
- **C++17** - Audio engine, LV2 host, X11 server
- **Oboe** - Low-latency audio I/O
- **lilv** - LV2 plugin loading and management
- **Cairo, EGL/GLES2** - rendering for plugin UIs
- **X11 emulation** - Custom minimal X11 server bridging native plugin UIs to Android surfaces

See [3rd_party/README.md](3rd_party/README.md) for the full list of dependencies.

## Windows VST plugins

In addition to the bundled LV2 plugins, the **full** flavor can host **Windows VST2/VST3**
plugins (32-bit x86 and 64-bit x64) directly on Android - no PC required. Each plugin runs inside
a bundled Windows compatibility layer:

- **[Wine](https://www.winehq.org/)** provides the Win32 API and PE loader, so the plugin's `.dll` / `.vst3` loads unmodified.
- **[FEX-Emu](https://fex-emu.com/)** JIT-translates the plugin's x86/x64 machine code to ARM64.
- The plugin editor is bridged through the same custom X11 server onto an Android surface; **DXVK → Turnip** (Mesa Vulkan on Adreno) translates Direct3D 11 plugin GUIs.

Import a plugin with the in-app VST manager (point it at a `.dll` or `.vst3`). Imported plugins
appear under the **Windows VST** group in the plugin browser - tagged with format (VST2/VST3) and
architecture (x86/x64) badges - and chain alongside LV2 plugins like any other effect.

> Windows VSTs run under emulation, so they use more CPU than native LV2 plugins, and plugins that
> require online or hardware DRM activation may not work. The Windows VST host is built only in the
> `full` flavor (`HAS_VST_HOST=true`); the `playstore` flavor omits it.

## License

GPLv3 - see [LICENSE](LICENSE).
