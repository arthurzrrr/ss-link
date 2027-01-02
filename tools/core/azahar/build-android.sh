#!/usr/bin/env bash
# Build the ss-link patched Azahar libretro core for Android ARM64.
# Usage: tools/core/azahar/build-android.sh [work-directory]
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
repo="$(cd "$here/../../.." && pwd)"
# shellcheck source=/dev/null
source <(tr -d '\r' < "$here/source.env")

ndk="${ANDROID_NDK_HOME:-${ANDROID_SDK_ROOT:-}/ndk/29.0.14206865}"
if [ ! -f "$ndk/build/cmake/android.toolchain.cmake" ]; then
  echo "Android NDK not found at $ndk. Set ANDROID_NDK_HOME." >&2
  exit 1
fi

work="${1:-${TMPDIR:-/tmp}/sslink-azahar-android-arm64}"
mkdir -p "$work"
source_name="azahar-unified-source-${AZAHAR_VERSION}.tar.xz"
source_url="$AZAHAR_REPO/releases/download/${AZAHAR_VERSION}/$source_name"

echo "== Downloading Azahar $AZAHAR_VERSION"
curl -fsSL --retry 3 -o "$work/$source_name" "$source_url"
echo "$AZAHAR_SOURCE_SHA256  $work/$source_name" | sha256sum -c -

rm -rf "$work/source" "$work/build" "$work/out"
mkdir -p "$work/source" "$work/out"
tar -xf "$work/$source_name" -C "$work/source" --strip-components=1 \
  --exclude='*/zstd/tests/cli-tests' --exclude='*/SoundTouchDLL/LazarusTest'
[ "$(tr -d '\r\n' < "$work/source/GIT-COMMIT")" = "$AZAHAR_COMMIT" ] || {
  echo "Downloaded source does not match $AZAHAR_COMMIT." >&2
  exit 1
}

# Patches are applied in lexical order; 08 uses a non-blocking Vulkan readback fence.
for patch in "$here/patches/"*.patch; do
  echo "== Applying $(basename "$patch")"
  tr -d '\r' < "$patch" | patch -d "$work/source" -p1 --binary --fuzz=0
done

cmake -S "$work/source" -B "$work/build" -G Ninja \
  -DCMAKE_BUILD_TYPE=Release \
  -DGIT_TAG="${AZAHAR_VERSION}-sslink.${SSLINK_BUILD}" \
  -DENABLE_LIBRETRO=ON \
  -DENABLE_VULKAN=ON \
  -DENABLE_LTO=ON \
  -DENABLE_TESTS=OFF \
  -DENABLE_QT=OFF \
  -DENABLE_SDL2=OFF \
  -DENABLE_ROOM=OFF \
  -DENABLE_WEB_SERVICE=OFF \
  -DENABLE_SCRIPTING=OFF \
  -DENABLE_CUBEB=OFF \
  -DENABLE_OPENAL=OFF \
  -DENABLE_LIBUSB=OFF \
  -DANDROID_PLATFORM=android-24 \
  -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
  -DANDROID_STL=c++_static \
  -DANDROID_ABI=arm64-v8a \
  -DCMAKE_SHARED_LINKER_FLAGS=-ldl

cmake --build "$work/build" --target azahar_libretro --config Release --parallel "$(nproc)"

core="$work/build/bin/Release/azahar_libretro.so"
if [ ! -f "$core" ]; then
  echo "Expected Android core not found: $core" >&2
  find "$work/build" -name 'azahar_libretro*' -type f -print
  exit 1
fi
llvm-strip -s "$core"
cp "$core" "$work/out/azahar_libretro_android.so"
cp "$work/source/LICENSE.txt" "$work/out/azahar-LICENSE.txt"
echo "== Android ARM64 core ready: $work/out"
