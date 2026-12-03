<#
.SYNOPSIS
  Windows counterpart of bundle_dylibs.sh / bundle_so_linux.sh.

.DESCRIPTION
  Run this script inside the (empty) target directory:

    powershell -ExecutionPolicy Bypass -File bundle_dlls_windows.ps1 C:\path\to\libheif\build

  It
    1. finds all DLLs and plugins in the build directory,
    2. copies them plus all non-system dependencies into the current
       directory (plugins into .\plugins),
    3. verifies the result,
    4. prints Java code listing all resources in load order.

  Windows has no RPATH: a DLL finds its dependencies only if they are already
  loaded in the process. Therefore the Java code must load the libraries in
  exactly the printed order (dependencies first).

  Dependencies are searched in: the directory of the referencing DLL, the
  whole build directory, PATH, vcpkg (VCPKG_ROOT) and the usual MSYS2 folders.
  No external tools are needed; the PE import tables are read directly.
#>

param(
  [Parameter(Mandatory = $true)]
  [string]$BuildDir
)

$ErrorActionPreference = 'Stop'

# Plugins (file name regex) that are NOT bundled
$ExcludePlugins = 'ffmpegdec|x264|x265'

# Microsoft Visual C++ runtime DLLs: located in the Windows directory, but may
# be missing on the user's machine, so they are bundled (app-local deployment)
$VcRuntimeRegex = '^(vcruntime|msvcp|concrt|vccorlib|vcomp)\d'

# ---------------------------------------------------------------------------

if (-not [System.IO.Path]::IsPathRooted($BuildDir) -or -not (Test-Path -LiteralPath $BuildDir)) {
  Write-Error "Usage: bundle_dlls_windows.ps1 <absolute-path-to-build-dir | absolute-path-to-dll>"
}

# A single DLL may be given instead of a build directory, e.g. a prebuilt
# C:\msys64\ucrt64\bin\libheif.dll; then only this DLL and its dependencies
# are bundled.
$SingleDll = $null
if (Test-Path -LiteralPath $BuildDir -PathType Leaf) {
  $SingleDll = (Resolve-Path -LiteralPath $BuildDir).Path
  $BuildDir  = [System.IO.Path]::GetDirectoryName($SingleDll)
}

$BuildDir  = (Resolve-Path -LiteralPath $BuildDir).Path.TrimEnd('\')
$TargetDir = (Get-Location).Path.TrimEnd('\')
$PluginDir = Join-Path $TargetDir 'plugins'
$WinDir    = $env:WINDIR.TrimEnd('\') + '\'
$script:Failed = $false

function Log([string]$msg)  { Write-Host "[bundle] $msg" }
function Warn([string]$msg) { Write-Host "[bundle] WARNING: $msg" -ForegroundColor Yellow; $script:Failed = $true }

# ---------------------------------------------------------------------------
# PE parsing: returns machine type and imported DLL names (normal + delay load)
# ---------------------------------------------------------------------------

function Get-PeInfo([string]$path) {
  $b = [System.IO.File]::ReadAllBytes($path)
  if ($b.Length -lt 64 -or $b[0] -ne 0x4D -or $b[1] -ne 0x5A) { return $null }   # "MZ"
  $pe = [BitConverter]::ToInt32($b, 0x3C)
  if ($pe -lt 0 -or $pe + 24 -gt $b.Length -or [BitConverter]::ToUInt32($b, $pe) -ne 0x00004550) { return $null }  # "PE\0\0"

  $machine     = [BitConverter]::ToUInt16($b, $pe + 4)
  $numSections = [BitConverter]::ToUInt16($b, $pe + 6)
  $optSize     = [BitConverter]::ToUInt16($b, $pe + 20)
  $characteristics = [BitConverter]::ToUInt16($b, $pe + 22)
  $opt         = $pe + 24
  $magic       = [BitConverter]::ToUInt16($b, $opt)
  if ($magic -eq 0x20B) { $dd = $opt + 112 } else { $dd = $opt + 96 }

  $sections = @()
  $sec = $opt + $optSize
  for ($i = 0; $i -lt $numSections; $i++) {
    $s = $sec + $i * 40
    $sections += [pscustomobject]@{
      VA      = [BitConverter]::ToUInt32($b, $s + 12)
      VSize   = [Math]::Max([BitConverter]::ToUInt32($b, $s + 8), [BitConverter]::ToUInt32($b, $s + 16))
      RawPtr  = [BitConverter]::ToUInt32($b, $s + 20)
    }
  }

  $rvaToOffset = {
    param([uint32]$rva)
    foreach ($s in $sections) {
      if ($rva -ge $s.VA -and $rva -lt ($s.VA + $s.VSize)) { return [int]($rva - $s.VA + $s.RawPtr) }
    }
    return -1
  }

  $readString = {
    param([int]$off)
    $end = $off
    while ($end -lt $b.Length -and $b[$end] -ne 0) { $end++ }
    return [System.Text.Encoding]::ASCII.GetString($b, $off, $end - $off)
  }

  $imports = New-Object System.Collections.Generic.List[string]

  # Data directory 1: import table (descriptors of 20 bytes)
  $impRva = [BitConverter]::ToUInt32($b, $dd + 8)
  if ($impRva -ne 0) {
    $off = & $rvaToOffset $impRva
    while ($off -ge 0 -and $off + 20 -le $b.Length) {
      $nameRva = [BitConverter]::ToUInt32($b, $off + 12)
      if ($nameRva -eq 0) { break }
      $nameOff = & $rvaToOffset $nameRva
      if ($nameOff -ge 0) { $imports.Add((& $readString $nameOff)) }
      $off += 20
    }
  }

  # Data directory 13: delay load import table (descriptors of 32 bytes)
  $delayRva = [BitConverter]::ToUInt32($b, $dd + 13 * 8)
  if ($delayRva -ne 0) {
    $off = & $rvaToOffset $delayRva
    while ($off -ge 0 -and $off + 32 -le $b.Length) {
      $nameRva = [BitConverter]::ToUInt32($b, $off + 4)
      if ($nameRva -eq 0) { break }
      $nameOff = & $rvaToOffset $nameRva
      if ($nameOff -ge 0) { $imports.Add((& $readString $nameOff)) }
      $off += 32
    }
  }

  switch ($machine) {
    0x8664  { $arch = 'x64' }
    0xAA64  { $arch = 'arm64' }
    0x014C  { $arch = 'x86' }
    default { $arch = ('0x{0:X4}' -f $machine) }
  }
  return [pscustomobject]@{
    Arch    = $arch
    IsDll   = (($characteristics -band 0x2000) -ne 0)
    Imports = $imports | Sort-Object -Unique
  }
}

# ---------------------------------------------------------------------------
# Dependency resolution
# ---------------------------------------------------------------------------

# Index of all DLLs in the build directory (name -> path), Release preferred
$BuildIndex = @{}
Get-ChildItem -LiteralPath $BuildDir -Recurse:(-not $SingleDll) -File -Filter *.dll |
  Where-Object { $_.FullName -notmatch '\\CMakeFiles\\' } |
  Sort-Object { if ($_.FullName -match '\\Debug\\') { 1 } else { 0 } } |
  ForEach-Object { if (-not $BuildIndex.ContainsKey($_.Name.ToLower())) { $BuildIndex[$_.Name.ToLower()] = $_.FullName } }

$SearchDirs = @()
$SearchDirs += ($env:PATH -split ';' | ForEach-Object { $_.Trim().Trim('"') } |
  Where-Object { $_ -and (Test-Path -LiteralPath $_ -PathType Container -ErrorAction SilentlyContinue) })
if ($env:VCPKG_ROOT) {
  $SearchDirs += Get-ChildItem -Path (Join-Path $env:VCPKG_ROOT 'installed\*\bin') -Directory -ErrorAction SilentlyContinue | ForEach-Object { $_.FullName }
}
foreach ($d in 'C:\msys64\ucrt64\bin', 'C:\msys64\mingw64\bin', 'C:\msys64\clang64\bin', 'C:\msys64\clangarm64\bin') {
  if (Test-Path -LiteralPath $d) { $SearchDirs += $d }
}

function Test-ApiSet([string]$name) { return $name -match '^(api|ext)-ms-' }

function Resolve-Dll([string]$name, [string]$originDir) {
  $p = Join-Path $originDir $name
  if (Test-Path -LiteralPath $p -PathType Leaf) { return $p }
  if ($BuildIndex.ContainsKey($name.ToLower())) { return $BuildIndex[$name.ToLower()] }
  foreach ($d in $SearchDirs) {
    $p = Join-Path $d $name
    if (Test-Path -LiteralPath $p -PathType Leaf) { return $p }
  }
  $p = Join-Path $env:WINDIR "System32\$name"
  if (Test-Path -LiteralPath $p -PathType Leaf) { return $p }
  return $null
}

function Test-SystemDll([string]$name, [string]$path) {
  if (Test-ApiSet $name) { return $true }
  if ($name -match $VcRuntimeRegex) { return $false }
  return ($path -and $path.StartsWith($WinDir, [StringComparison]::OrdinalIgnoreCase))
}

# ---------------------------------------------------------------------------
# Copy
# ---------------------------------------------------------------------------

$Seen = @{}       # lower-case name -> $true
$Arch = @{}       # relative path -> arch

function Copy-WithDeps([string]$src, [string]$destDir) {
  $name = [System.IO.Path]::GetFileName($src)
  if ($Seen.ContainsKey($name.ToLower())) { return }
  $Seen[$name.ToLower()] = $true

  Log "  + $name  <- $src"
  if (-not (Test-Path -LiteralPath $destDir)) { New-Item -ItemType Directory -Path $destDir | Out-Null }
  Copy-Item -LiteralPath $src -Destination (Join-Path $destDir $name) -Force

  $info = Get-PeInfo $src
  if (-not $info) { Warn "$name is not a valid PE file"; return }
  $originDir = [System.IO.Path]::GetDirectoryName($src)

  foreach ($dep in $info.Imports) {
    if (Test-ApiSet $dep) { continue }
    $depPath = Resolve-Dll $dep $originDir
    if (Test-SystemDll $dep $depPath) { continue }
    if (-not $depPath) { Warn "cannot resolve '$dep' (needed by $name)"; continue }
    Copy-WithDeps $depPath $TargetDir
  }
}

Log "build dir:  $BuildDir"
Log "target dir: $TargetDir"

if ($SingleDll) {
  $candidates = @(Get-Item -LiteralPath $SingleDll)
} else {
  $candidates = Get-ChildItem -LiteralPath $BuildDir -Recurse -File -Filter *.dll |
    Where-Object { $_.FullName -notmatch '\\CMakeFiles\\' -and $_.FullName -notmatch '\\Debug\\' -and $_.FullName -notmatch 'pixbuf' } |
    Sort-Object FullName
}

$mainCount = 0
foreach ($f in $candidates) {
  $isPlugin = $f.FullName -match '\\plugins\\'
  if ($isPlugin) {
    if ($ExcludePlugins -and $f.Name -match $ExcludePlugins) { Log "  - $($f.Name) (excluded)"; continue }
    Copy-WithDeps $f.FullName $PluginDir
  } else {
    # Only libraries built by this project, not DLLs that vcpkg copied next
    # to the example programs (those are pulled in as dependencies anyway)
    if ($f.DirectoryName -match '\\examples(\\|$)') { continue }
    Copy-WithDeps $f.FullName $TargetDir
    $mainCount++
  }
}

if ($Seen.Count -eq 0) { Write-Error "[bundle] no DLLs found in $BuildDir" }

# ---------------------------------------------------------------------------
# Verify
# ---------------------------------------------------------------------------

Log "verifying"
$files = @(Get-ChildItem -LiteralPath $TargetDir -File -Filter *.dll)
if (Test-Path -LiteralPath $PluginDir) { $files += Get-ChildItem -LiteralPath $PluginDir -File -Filter *.dll }

$archs = @{}
foreach ($f in $files) {
  $rel  = $f.FullName.Substring($TargetDir.Length + 1)
  $info = Get-PeInfo $f.FullName
  foreach ($dep in $info.Imports) {
    if (Test-ApiSet $dep) { continue }
    if (Test-Path -LiteralPath (Join-Path $TargetDir $dep)) { continue }
    $sys = Join-Path $env:WINDIR "System32\$dep"
    if ((Test-Path -LiteralPath $sys) -and ($dep -notmatch $VcRuntimeRegex)) { continue }
    Warn "${rel}: dependency not in bundle: $dep"
  }
  $archs[$info.Arch] = $true
  Write-Host ("[bundle]   {0,-40} {1}" -f $rel, $info.Arch)
}
if ($archs.Count -gt 1) { Warn "mixed architectures in bundle: $($archs.Keys -join ', ')" }

if ($script:Failed) {
  Write-Host "[bundle] finished WITH PROBLEMS, see warnings above" -ForegroundColor Red
  exit 2
}
Log "done"

# ---------------------------------------------------------------------------
# Java code: libraries in load order (dependencies first)
# ---------------------------------------------------------------------------

# Resource path = part after src\main\resources (or ressources)
if ($TargetDir -match '\\src\\main\\res+ources(\\.*)$') {
  $resPrefix = $Matches[1] -replace '\\', '/'
} else {
  $resPrefix = '/lib/' + [System.IO.Path]::GetFileName($TargetDir)
}

$order   = New-Object System.Collections.Generic.List[string]
$visited = @{}

function Visit([string]$name) {
  if ($visited.ContainsKey($name.ToLower())) { return }
  $visited[$name.ToLower()] = $true
  $info = Get-PeInfo (Join-Path $TargetDir $name)
  foreach ($dep in $info.Imports) {
    $depFile = Get-ChildItem -LiteralPath $TargetDir -File -Filter $dep -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($depFile) { Visit $depFile.Name }
  }
  $order.Add($name)
}

Get-ChildItem -LiteralPath $TargetDir -File -Filter *.dll | Sort-Object Name | ForEach-Object { Visit $_.Name }

$libs = ($order | ForEach-Object { "`"$resPrefix/$_`"" }) -join ', '
Write-Host ""
Write-Host "// ---- Java: libraries (load in exactly this order, dependencies first) ----"
Write-Host "loadLibraryFromJar = NativeUtils.loadLibraryFromJar(tempDir, $libs);"

if (Test-Path -LiteralPath $PluginDir) {
  $plugins = (Get-ChildItem -LiteralPath $PluginDir -File -Filter *.dll | Sort-Object Name |
    ForEach-Object { "`"$resPrefix/plugins/$($_.Name)`"" }) -join ', '
  Write-Host ""
  Write-Host "// ---- Java: libheif plugins (extract to <tempDir>\plugins, do not System.load) ----"
  Write-Host "String[] heifPlugins = { $plugins };"
}
