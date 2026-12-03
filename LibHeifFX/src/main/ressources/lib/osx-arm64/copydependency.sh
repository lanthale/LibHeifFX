#!/bin/bash
#
# bundle_dylibs.sh <absolute-path-to-build-dir>
#
# Run this script inside the (empty) target directory. It
#   1. finds all shared libraries and plugins in the build directory,
#   2. copies them plus all non-system dependencies (e.g. from Homebrew)
#      into the current directory (plugins into ./plugins),
#   3. rewrites all references to @rpath, so the bundle is relocatable,
#   4. signs everything (ad-hoc, or with $SIGN_ID if set) and verifies it.
#
# Compatible with the bash 3.2 that ships with macOS.

set -eo pipefail

BUILD_DIR="${1%/}"
if [[ $# -ne 1 || "$BUILD_DIR" != /* || ! -d "$BUILD_DIR" ]]; then
  echo "Usage: $(basename "$0") <absolute-path-to-build-dir>" >&2
  exit 1
fi

# Plugins (file name regex) that are NOT bundled, e.g. "ffmpegdec|x264|x265"
EXCLUDE_PLUGINS="ffmpegdec|x264|x265"

# All work (copy, rewrite, sign) happens in a staging directory on the local
# disk, because some volumes keep attaching extended attributes, which makes
# codesign fail ("resource fork, Finder information, or similar detritus").
# The signed result is copied to the target directory without attributes.
FINAL_DIR="$(pwd -P)"
TARGET_DIR="$(mktemp -d)"
PLUGIN_DIR="$TARGET_DIR/plugins"
SEEN="$(mktemp)"
trap 'rm -f "$SEEN"; rm -rf "$TARGET_DIR"' EXIT
FAILED=0

log()  { echo "[bundle] $*"; }
warn() { echo "[bundle] WARNING: $*" >&2; FAILED=1; }

# Absolute physical path of a file (resolves symlinks)
real_path() {
  local p="$1" t
  while [[ -L "$p" ]]; do
    t="$(readlink "$p")"
    if [[ "$t" == /* ]]; then p="$t"; else p="$(dirname "$p")/$t"; fi
  done
  echo "$(cd "$(dirname "$p")" && pwd -P)/$(basename "$p")"
}

is_macho() {
  [[ -f "$1" && ! -L "$1" ]] || return 1
  case "$(file -b "$1")" in *Mach-O*) return 0 ;; *) return 1 ;; esac
}

is_system_lib() {
  case "$1" in /usr/lib/*|/System/*) return 0 ;; *) return 1 ;; esac
}

# Install name of a dylib (empty for plugins/bundles)
get_id() {
  otool -D "$1" | awk 'NR > 1 && !/:$/ && !done { print; done = 1 }'
}

# Referenced libraries of a file, without its own install name
get_deps() {
  otool -L "$1" | awk -v id="$(get_id "$1")" 'NR > 1 && !/:$/ { if ($1 != id) print $1 }' | sort -u
}

get_rpaths() {
  otool -l "$1" | awk '/cmd LC_RPATH/ { getline; getline; print $2 }' | sort -u
}

# Finds the file behind a reference; $2 is the original location of the
# referencing file (needed for @loader_path and @rpath)
resolve_dep() {
  local dep="$1" dir rp
  dir="$(dirname "$2")"
  case "$dep" in
    @loader_path/*) rp="$dir/${dep#@loader_path/}"; [[ -f "$rp" ]] && { echo "$rp"; return 0; } ;;
    @rpath/*)
      while read -r rp; do
        rp="${rp/@loader_path/$dir}/${dep#@rpath/}"
        [[ -f "$rp" ]] && { echo "$rp"; return 0; }
      done < <(get_rpaths "$2")
      for rp in "$BUILD_DIR" /opt/homebrew/lib /usr/local/lib; do
        rp="$(find "$rp" -name "$(basename "$dep")" -not -type d 2>/dev/null | head -1)"
        [[ -n "$rp" ]] && { echo "$rp"; return 0; }
      done
      ;;
    /*) [[ -f "$dep" ]] && { echo "$dep"; return 0; } ;;
  esac
  return 1
}

# Copies a file into a directory and recursively all of its dependencies
copy_with_deps() {
  local src dest_dir="$2" name dep dep_src
  src="$(real_path "$1")"
  name="$(get_id "$src")"
  name="$(basename "${name:-$src}")"
  grep -qxF "$name" "$SEEN" && return 0
  echo "$name" >> "$SEEN"

  log "  + $name  <- $src"
  [[ -e "$dest_dir/$name" ]] && chmod u+w "$dest_dir/$name"
  cp -f "$src" "$dest_dir/$name"
  chmod 644 "$dest_dir/$name"

  while read -r dep; do
    [[ -z "$dep" ]] && continue
    is_system_lib "$dep" && continue
    if dep_src="$(resolve_dep "$dep" "$src")"; then
      copy_with_deps "$dep_src" "$TARGET_DIR"
    else
      warn "cannot resolve '$dep' (needed by $name)"
    fi
  done < <(get_deps "$src")
}

# Points all references to @rpath and sets a single rpath
fix_file() {
  local f="$1" rpath="$2" dep args=() rp
  [[ -n "$(get_id "$f")" ]] && args+=(-id "@rpath/$(basename "$f")")
  while read -r dep; do
    [[ -z "$dep" ]] && continue
    is_system_lib "$dep" && continue
    [[ "$dep" == "@rpath/$(basename "$dep")" ]] && continue
    args+=(-change "$dep" "@rpath/$(basename "$dep")")
  done < <(get_deps "$f")
  while read -r rp; do
    [[ -n "$rp" ]] && { install_name_tool -delete_rpath "$rp" "$f" 2>/dev/null || true; }
  done < <(get_rpaths "$f")
  if [[ ${#args[@]} -gt 0 ]]; then
    install_name_tool "${args[@]}" "$f" 2>&1 | grep -v 'invalidate the code signature' || true
  fi
  install_name_tool -add_rpath "$rpath" "$f" 2>&1 | grep -v 'invalidate the code signature' || true
}

# ---------------------------------------------------------------------------

log "build dir:  $BUILD_DIR"
log "target dir: $FINAL_DIR"

# 1. + 2. find libraries and plugins in the build dir and copy them
while IFS= read -r f; do
  if [[ -n "$EXCLUDE_PLUGINS" && "$(basename "$f")" =~ $EXCLUDE_PLUGINS ]]; then
    log "  - $(basename "$f") (excluded)"
    continue
  fi
  case "$(file -b "$f")" in
    *"shared library"*)
      case "$f" in
        */plugins/*) mkdir -p "$PLUGIN_DIR"; copy_with_deps "$f" "$PLUGIN_DIR" ;;
        *)           copy_with_deps "$f" "$TARGET_DIR" ;;
      esac
      ;;
    *bundle*)
      # Loadable modules are plugins (the gdk-pixbuf loader is not needed)
      case "$f" in
        *pixbuf*) ;;
        *) mkdir -p "$PLUGIN_DIR"; copy_with_deps "$f" "$PLUGIN_DIR" ;;
      esac
      ;;
  esac
done < <(find "$BUILD_DIR" -type f \( -name '*.dylib' -o -name '*.so' \) -not -path '*/CMakeFiles/*' | sort)

[[ -s "$SEEN" ]] || { echo "[bundle] ERROR: no libraries found in $BUILD_DIR" >&2; exit 1; }

# 3. rewrite references
log "rewriting load paths"
for f in "$TARGET_DIR"/*; do
  if is_macho "$f"; then fix_file "$f" "@loader_path"; fi
done
for f in "$PLUGIN_DIR"/*; do
  if is_macho "$f"; then fix_file "$f" "@loader_path/.."; fi
done

# 4. sign and verify
log "signing with '${SIGN_ID:--}'"
for f in "$TARGET_DIR"/* "$PLUGIN_DIR"/*; do
  is_macho "$f" || continue
  rel="${f#$TARGET_DIR/}"
  # Extended attributes (e.g. com.apple.provenance) can make codesign fail
  xattr -c "$f" 2>/dev/null || true
  if [[ -n "$SIGN_ID" ]]; then
    out="$(codesign --force --timestamp --options runtime --sign "$SIGN_ID" "$f" 2>&1)" \
      || warn "$rel: codesign failed: $(echo "$out" | grep -v 'replacing existing signature')"
  else
    out="$(codesign --force --sign - "$f" 2>&1)" \
      || warn "$rel: codesign failed: $(echo "$out" | grep -v 'replacing existing signature')"
  fi

  while read -r dep; do
    [[ -z "$dep" ]] && continue
    is_system_lib "$dep" && continue
    case "$dep" in
      @rpath/*) [[ -f "$TARGET_DIR/${dep#@rpath/}" ]] || warn "$rel: missing $dep" ;;
      *)        warn "$rel: still references $dep" ;;
    esac
  done < <(get_deps "$f")
  get_rpaths "$f" | grep -q '^@loader_path' || warn "$rel: rpath could not be set"
  printf '[bundle]   %-40s %s\n' "$rel" "$(lipo -archs "$f" 2>/dev/null)"
done

# 5. copy the signed result to the target directory (without attributes)
if [[ $FAILED -ne 0 ]]; then
  echo "[bundle] finished WITH PROBLEMS, nothing copied to $FINAL_DIR" >&2
  exit 2
fi
log "copying to $FINAL_DIR"
ditto --norsrc --noextattr --noqtn "$TARGET_DIR" "$FINAL_DIR"

for f in "$FINAL_DIR"/* "$FINAL_DIR"/plugins/*; do
  is_macho "$f" || continue
  codesign --verify "$f" >/dev/null 2>&1 || warn "${f#$FINAL_DIR/}: signature invalid after copy"
done

if [[ $FAILED -ne 0 ]]; then
  echo "[bundle] finished WITH PROBLEMS, see warnings above" >&2
  exit 2
fi
log "done"