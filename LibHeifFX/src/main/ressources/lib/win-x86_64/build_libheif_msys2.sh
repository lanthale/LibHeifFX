#!/usr/bin/env bash
# Builds libheif for Windows x86_64 as a decoder-only, LGPL-compatible DLL
# (no x264/x265 or other encoders) and collects all required DLLs.
#
# Run inside the "MSYS2 UCRT64" shell (not "MSYS2 MSYS"!):
#   bash build_libheif_msys2.sh
#
# Result: ~/libheif-win/dlls  -> copy its content to src/main/ressources/lib/win-x86_64
set -euo pipefail

VERSION=1.23.7
PREFIX="$HOME/libheif-win"
WORK="$HOME/libheif-build"

if [ "${MSYSTEM:-}" != "UCRT64" ]; then
  echo "Please start this script in the 'MSYS2 UCRT64' shell (MSYSTEM is '${MSYSTEM:-unset}')." >&2
  exit 1
fi

# 1. Toolchain and decoder libraries (all LGPL/BSD, no GPL)
pacman -S --needed --noconfirm \
  git \
  mingw-w64-ucrt-x86_64-toolchain \
  mingw-w64-ucrt-x86_64-cmake \
  mingw-w64-ucrt-x86_64-ninja \
  mingw-w64-ucrt-x86_64-pkgconf \
  mingw-w64-ucrt-x86_64-libde265 \
  mingw-w64-ucrt-x86_64-dav1d \
  mingw-w64-ucrt-x86_64-libjpeg-turbo \
  mingw-w64-ucrt-x86_64-openjpeg2 \
  mingw-w64-ucrt-x86_64-libwebp \
  mingw-w64-ucrt-x86_64-zlib

# 2. Source code
mkdir -p "$WORK"
cd "$WORK"
if [ ! -d "libheif-$VERSION" ]; then
  git clone --depth 1 --branch "v$VERSION" https://github.com/strukturag/libheif.git "libheif-$VERSION"
fi

# 3. Configure: decoders built into libheif.dll, no plugins, no encoders
rm -rf build
cmake -S "libheif-$VERSION" -B build -G Ninja \
  -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_INSTALL_PREFIX="$PREFIX" \
  -DBUILD_SHARED_LIBS=ON \
  -DBUILD_TESTING=OFF \
  -DBUILD_DOCUMENTATION=OFF \
  -DWITH_EXAMPLES=OFF \
  -DWITH_GDK_PIXBUF=OFF \
  -DWITH_FUZZERS=OFF \
  -DENABLE_PLUGIN_LOADING=OFF \
  -DWITH_LIBSHARPYUV=ON \
  -DWITH_LIBDE265=ON \
  -DWITH_DAV1D=ON \
  -DWITH_JPEG_DECODER=ON \
  -DWITH_OpenJPEG_DECODER=ON \
  -DWITH_AOM_DECODER=OFF \
  -DWITH_OpenH264_DECODER=OFF \
  -DWITH_OPENJPH_DECODER=OFF \
  -DWITH_VVDEC=OFF \
  -DWITH_FFMPEG_DECODER=OFF \
  -DWITH_X265=OFF \
  -DWITH_X264=OFF \
  -DWITH_AOM_ENCODER=OFF \
  -DWITH_RAV1E=OFF \
  -DWITH_SvtEnc=OFF \
  -DWITH_KVAZAAR=OFF \
  -DWITH_JPEG_ENCODER=OFF \
  -DWITH_OpenJPEG_ENCODER=OFF \
  -DWITH_OPENJPH_ENCODER=OFF \
  -DWITH_OpenH264_ENCODER=OFF \
  -DWITH_UVG266=OFF \
  -DWITH_VVENC=OFF

# 4. Build and install
cmake --build build
cmake --install build

# 5. Collect libheif.dll and all DLLs it needs from /ucrt64 (system DLLs are skipped)
OUT="$PREFIX/dlls"
rm -rf "$OUT"
mkdir -p "$OUT"
cp "$PREFIX/bin/libheif.dll" "$OUT/"
ldd "$OUT/libheif.dll" | awk '/\/ucrt64\// {print $3}' | sort -u | while read -r dll; do
  cp "$dll" "$OUT/"
done

echo
echo "=== License check ==="
ldd "$OUT/libheif.dll" | grep -iE "x26[45]" && echo "WARNING: GPL encoder linked!" || echo "OK: no x264/x265 linked"
echo
echo "DLLs in $OUT:"
ls -la "$OUT"
