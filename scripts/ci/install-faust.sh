#!/usr/bin/env bash
# Install the two Faust C++ backends used by DoubleTracker and Racktifier.
# Usage: scripts/ci/install-faust.sh <install-prefix> [local-release-tarball]
set -euo pipefail

version=2.95.5
sha256=0ae56172af8b44199b7cecf4ac96fc613a6ead69b8e244bd524464e5e4a1b98e
prefix="${1:?Specify the Faust install prefix}"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
archive="${2:-$work/faust.tar.gz}"
if [ -z "${2:-}" ]; then
    curl -fL --retry 3 -o "$archive" \
        "https://github.com/grame-cncm/faust/releases/download/$version/faust-$version.tar.gz"
fi
printf '%s  %s\n' "$sha256" "$archive" | sha256sum --check
tar -xzf "$archive" -C "$work"
cmake -S "$work/faust-$version/build" -B "$work/out" -G Ninja \
    -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX="$prefix" \
    -DCPP_BACKEND=COMPILER -DOLDCPP_BACKEND=COMPILER \
    -DINCLUDE_OSC=OFF -DINCLUDE_HTTP=OFF
cmake --build "$work/out" --parallel "${CMAKE_BUILD_PARALLEL_LEVEL:-$(nproc)}"
cmake --install "$work/out" > "$work/install.log"
"$prefix/bin/faust" --version
if [ -n "${GITHUB_PATH:-}" ]; then
    echo "$prefix/bin" >> "$GITHUB_PATH"
fi
