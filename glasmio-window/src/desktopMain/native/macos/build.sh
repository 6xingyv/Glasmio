#!/bin/sh
# SPDX-License-Identifier: Apache-2.0
set -eu
if [ "$(uname -s)" != Darwin ]; then
    echo 'The macOS AppKit bridge requires macOS and Xcode Command Line Tools.' >&2
    exit 1
fi
if [ "$#" -ne 1 ]; then
    echo "Usage: $0 RESOURCE_ROOT" >&2
    exit 2
fi
source_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
java_home=${JAVA_HOME:-$(/usr/libexec/java_home -v 21)}
arch=${GLASMIO_MACOS_ARCH:-$(uname -m)}
case "$arch" in
    arm64|aarch64) target=arm64; resource_arch=arm64 ;;
    x86_64|amd64) target=x86_64; resource_arch=x64 ;;
    *) echo "Unsupported macOS arch: $arch" >&2; exit 2 ;;
esac
output="$1/glasmio-window/macos/$resource_arch/libglasmio_window_macos.dylib"
mkdir -p "$(dirname -- "$output")"
xcrun --sdk macosx clang -arch "$target" -mmacosx-version-min=11.0 \
    -dynamiclib -fobjc-arc -fblocks -Wall -Wextra -Werror \
    -I"$java_home/include" -I"$java_home/include/darwin" \
    -framework AppKit -framework QuartzCore \
    "$source_dir/MacWindowMaterial.m" "$source_dir/MacWindowMaterialJni.m" -o "$output"
