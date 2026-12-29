#!/bin/sh
# SPDX-License-Identifier: Apache-2.0
set -eu
if [ "$(uname -s)" != Darwin ]; then
    echo 'Run this check in a macOS graphical session with Xcode Command Line Tools.' >&2
    exit 1
fi
source_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
test_file="$source_dir/../../../desktopTest/native/macos/MacWindowMaterialTest.m"
scratch=$(mktemp -d "${TMPDIR:-/tmp}/glasmio-window-check.XXXXXXXX")
trap 'rm -r "$scratch"' EXIT HUP INT TERM
xcrun --sdk macosx clang -mmacosx-version-min=11.0 -fobjc-arc -fblocks \
    -Wall -Wextra -Werror -framework AppKit -framework QuartzCore \
    -I"$source_dir" "$source_dir/MacWindowMaterial.m" "$test_file" -o "$scratch/check"
"$scratch/check"
