#!/bin/bash
#
# bundle_so_linux.sh <absolute-path-to-build-dir>
#
# Linux counterpart of bundle_dylibs.sh. Run this script inside the (empty)
# target directory. It
#   1. finds all shared libraries and plugins in the build directory,
#   2. copies them plus all non-system dependencies into the current
#      directory (plugins into ./plugins),
#   3. sets RUNPATH to $ORIGIN (plugins: $ORIGIN/..), so the bundle is
#      relocatable,
#   4. verifies the result and prints the required glibc version,
#   5. prints Java code listing all resources.
#
# Requires: readelf, ldd, patchelf (sudo apt install patchelf)

set -eo pipefail

# Plugins (file name regex) that are NOT bundled
EXCLUDE_PLUGINS="ffmpegdec|x264|x265"

# Libraries that are part of every Linux system and must NOT be bundled
# (glibc, compiler runtime, zlib)
SYSTEM_LIBS='^(linux-vdso|linux-gate|ld-linux.*|libc|libm|libmvec|libdl|libpthread|librt|libresolv|libutil|libstdc\+\+|libgcc_s|libz)\.so'

BUILD_DIR="${1%/}"
if [[ $# -ne 1 || "$BUILD_DIR" != /* || ! -d "$BUILD_DIR" ]]; then
  echo "Usage: $(basename "$0") <absolute-path-to-build-dir>" >&2
  exit 1
fi

for tool in readelf ldd patchelf; do
  command -v "$tool" >/dev/null 2>&1 || { echo "[bundle] ERROR: '$tool' not found (sudo apt install patchelf binutils)" >&2; exit 1; }
done

TARGET_DIR="$(pwd -P)"
PLUGIN_DIR="$TARGET_DIR/plugins"
SEEN="$(mktemp)"
trap 'rm -f "$SEEN"' EXIT
FAILED=0

log()  { echo "[bundle] $*"; }
warn() { echo "[bundle] WARNING: $*" >&2; FAILED=1; }

is_system_lib() { [[ "$1" =~ $SYSTEM_LIBS ]]; }

# True for ELF shared objects (libraries and plugins), not symlinks
is_shared_object() {
  [[ -f "$1" && ! -L "$1" ]] || return 1
  readelf -h "$1" 2>/dev/null | grep -q 'Type:.*DYN'
}

get_soname() { readelf -d "$1" 2>/dev/null | sed -n 's/.*(SONAME).*\[\(.*\)\]/\1/p'; }
get_needed() { readelf -d "$1" 2>/dev/null | sed -n 's/.*(NEEDED).*\[\(.*\)\]/\1/p'; }
get_runpath() { readelf -d "$1" 2>/dev/null | sed -n 's/.*(\(RUNPATH\|RPATH\)).*\[\(.*\)\]/\2/p'; }

# Copies a file into a directory under its SONAME (if not yet copied)
copy_file() {
  local src="$1" dest_dir="$2" name="$3"
  grep -qxF "$name" "$SEEN" && return 1
  echo "$name" >> "$SEEN"
  log "  + $name  <- $src"
  [[ -e "$dest_dir/$name" ]] && chmod u+w "$dest_dir/$name"
  cp -f "$src" "$dest_dir/$name"
  chmod 644 "$dest_dir/$name"
  return 0
}

# Copies a library/plugin and all of its (transitive) non-system dependencies
copy_with_deps() {
  local src dest_dir="$2" name dep_name dep_path
  src="$(readlink -f "$1")"
  name="$(get_soname "$src")"
  name="${name:-$(basename "$src")}"
  copy_file "$src" "$dest_dir" "$name" || return 0

  # ldd resolves the complete dependency tree (using the build RUNPATHs)
  while read -r dep_name dep_path; do
    [[ -z "$dep_name" ]] && continue
    is_system_lib "$dep_name" && continue
    if [[ "$dep_path" == "not" || ! -f "$dep_path" ]]; then
      warn "cannot resolve '$dep_name' (needed by $name)"
      continue
    fi
    copy_file "$(readlink -f "$dep_path")" "$TARGET_DIR" "$dep_name" || true
  done < <(ldd "$src" 2>/dev/null | awk '/=>/ { print $1, $3 }')
}

# ---------------------------------------------------------------------------

log "build dir:  $BUILD_DIR"
log "target dir: $TARGET_DIR"

# 1. + 2. find libraries and plugins in the build dir and copy them
while IFS= read -r f; do
  is_shared_object "$f" || continue
  fname="$(basename "$f")"
  case "$f" in
    *pixbuf*) continue ;;   # gdk-pixbuf loader is not needed
    */plugins/*)
      if [[ -n "$EXCLUDE_PLUGINS" && "$fname" =~ $EXCLUDE_PLUGINS ]]; then
        log "  - $fname (excluded)"
        continue
      fi
      mkdir -p "$PLUGIN_DIR"
      copy_with_deps "$f" "$PLUGIN_DIR"
      ;;
    *)
      copy_with_deps "$f" "$TARGET_DIR"
      ;;
  esac
done < <(find "$BUILD_DIR" \( -name '*.so' -o -name '*.so.*' \) -type f -not -path '*/CMakeFiles/*' | sort)

[[ -s "$SEEN" ]] || { echo "[bundle] ERROR: no libraries found in $BUILD_DIR" >&2; exit 1; }

# 3. set RUNPATH
log "setting RUNPATH"
for f in "$TARGET_DIR"/*; do
  is_shared_object "$f" && patchelf --set-rpath '$ORIGIN' "$f"
done
for f in "$PLUGIN_DIR"/*; do
  is_shared_object "$f" && patchelf --set-rpath '$ORIGIN/..' "$f"
done

# 4. verify
log "verifying"
GLIBC_MAX=""
GLIBCXX_MAX=""
for f in "$TARGET_DIR"/* "$PLUGIN_DIR"/*; do
  is_shared_object "$f" || continue
  rel="${f#$TARGET_DIR/}"
  while read -r dep; do
    [[ -z "$dep" ]] && continue
    is_system_lib "$dep" && continue
    [[ -f "$TARGET_DIR/$dep" ]] || warn "$rel: dependency not in bundle: $dep"
  done < <(get_needed "$f")
  case "$(get_runpath "$f")" in
    '$ORIGIN'|'$ORIGIN/..') ;;
    *) warn "$rel: RUNPATH not set" ;;
  esac
  v="$(readelf -V "$f" 2>/dev/null | grep -o 'GLIBC_[0-9.]*' | sort -uV | tail -1 || true)"
  [[ -n "$v" ]] && GLIBC_MAX="$(printf '%s\n%s\n' "$GLIBC_MAX" "$v" | sort -V | tail -1)"
  v="$(readelf -V "$f" 2>/dev/null | grep -o 'GLIBCXX_[0-9.]*' | sort -uV | tail -1 || true)"
  [[ -n "$v" ]] && GLIBCXX_MAX="$(printf '%s\n%s\n' "$GLIBCXX_MAX" "$v" | sort -V | tail -1)"
  printf '[bundle]   %-40s %s\n' "$rel" "$(readelf -h "$f" | sed -n 's/.*Machine: *//p')"
done

log "requires at least: ${GLIBC_MAX:-?}, ${GLIBCXX_MAX:-no libstdc++}"

if [[ $FAILED -ne 0 ]]; then
  echo "[bundle] finished WITH PROBLEMS, see warnings above" >&2
  exit 2
fi
log "done"

# 5. print Java code with all resources, dependencies before their users

# Resource path = part after src/main/resources (or ressources)
RES_PREFIX="${TARGET_DIR#*/src/main/resources}"
[[ "$RES_PREFIX" == "$TARGET_DIR" ]] && RES_PREFIX="${TARGET_DIR#*/src/main/ressources}"
[[ "$RES_PREFIX" == "$TARGET_DIR" ]] && RES_PREFIX="/lib/$(basename "$TARGET_DIR")"

ORDER="$(mktemp)"
VISITED="$(mktemp)"

# Depth-first walk: writes a library after all libraries it depends on
visit() {
  local name="$1" dep
  grep -qxF "$name" "$VISITED" && return 0
  echo "$name" >> "$VISITED"
  while read -r dep; do
    [[ -f "$TARGET_DIR/$dep" ]] && visit "$dep"
  done < <(get_needed "$TARGET_DIR/$name")
  echo "$name" >> "$ORDER"
}

for f in "$TARGET_DIR"/*; do
  is_shared_object "$f" && visit "$(basename "$f")"
done

JAVA_LIBS="loadLibraryFromJar = NativeUtils.loadLibraryFromJar(tempDir"
while read -r name; do
  JAVA_LIBS="$JAVA_LIBS, \"$RES_PREFIX/$name\""
done < "$ORDER"
JAVA_LIBS="$JAVA_LIBS);"

JAVA_PLUGINS="String[] heifPlugins = {"
sep=""
for f in "$PLUGIN_DIR"/*; do
  is_shared_object "$f" || continue
  JAVA_PLUGINS="$JAVA_PLUGINS$sep \"$RES_PREFIX/plugins/$(basename "$f")\""
  sep=","
done
JAVA_PLUGINS="$JAVA_PLUGINS };"

rm -f "$ORDER" "$VISITED"

echo
echo "// ---- Java: libraries (dependencies first) ----"
echo "$JAVA_LIBS"
if [[ "$sep" == "," ]]; then
  echo
  echo "// ---- Java: libheif plugins (extract to <tempDir>/plugins, do not System.load) ----"
  echo "$JAVA_PLUGINS"
fi
