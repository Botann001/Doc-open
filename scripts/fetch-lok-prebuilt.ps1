<#
.SYNOPSIS
    Mengunduh dan mengekstrak biner LibreOfficeKit (arm64-v8a) dan aset Collabora Online
    dari rilis resmi Libreon (MPL-2.0 / GPL-3.0-or-later) ke third_party/lok/.
#>
param(
    [string]$Version = "1.0.1",
    [string]$Abi = "arm64-v8a"
)

$ErrorActionPreference = "Stop"
$RepoRoot = Split-Path -Parent $PSScriptRoot
$TmpDir = Join-Path $env:TEMP "docopen_lok_$Version"
$ApkName = "Libreon-$Version-$Abi.apk"
$ApkPath = Join-Path $TmpDir $ApkName
$OutRoot = Join-Path $RepoRoot "third_party\lok"

New-Item -ItemType Directory -Force -Path $TmpDir | Out-Null
Write-Host "Mengunduh $ApkName..."
curl.exe -L -sS -o $ApkPath "https://github.com/jainiakhil/Libreon/releases/download/v$Version/$ApkName"

Add-Type -AssemblyName System.IO.Compression.FileSystem
if (Test-Path $OutRoot) { Remove-Item -Recurse -Force $OutRoot }
$JniOut = Join-Path $OutRoot "jniLibs\$Abi"
$AssetsOut = Join-Path $OutRoot "assets"
New-Item -ItemType Directory -Force -Path $JniOut, $AssetsOut | Out-Null

$ExcludeLibs = @("libandroidx.graphics.path.so", "liboopdf.so", "libpdfium.so")
$IncludePrefixes = @("assets/dist/", "assets/program/", "assets/share/", "assets/unpack/")
$IncludeFiles = @("assets/license.html", "assets/notice.txt")

$zip = [System.IO.Compression.ZipFile]::OpenRead($ApkPath)
try {
    foreach ($entry in $zip.Entries) {
        if ($entry.FullName.EndsWith("/")) { continue }
        if ($entry.FullName.StartsWith("lib/$Abi/")) {
            $base = [System.IO.Path]::GetFileName($entry.FullName)
            if ($ExcludeLibs -contains $base) { continue }
            [System.IO.Compression.ZipFileExtensions]::ExtractToFile($entry, (Join-Path $JniOut $base), $true)
        } elseif (($IncludeFiles -contains $entry.FullName) -or ($IncludePrefixes | Where-Object { $entry.FullName.StartsWith($_) })) {
            $rel = $entry.FullName.Substring("assets/".Length)
            $dest = Join-Path $AssetsOut $rel
            New-Item -ItemType Directory -Force -Path ([System.IO.Path]::GetDirectoryName($dest)) | Out-Null
            [System.IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $dest, $true)
        }
    }
} finally {
    $zip.Dispose()
}

Write-Host "Selesai mengekstrak LibreOfficeKit ($Abi) ke $OutRoot"
