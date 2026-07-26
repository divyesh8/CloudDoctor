# Compiles the probe. No dependencies, no build tool -- javac only.
# --release 21 so the artifact runs on any JDK 21+, even though we build on 26.

$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot

$sources = Get-ChildItem -Path (Join-Path $root 'probe\src') -Recurse -Filter '*.java' |
           ForEach-Object { $_.FullName }

if (-not $sources) { throw 'no java sources found under probe\src' }

$outDir = Join-Path $root 'out\probe'
New-Item -ItemType Directory -Force -Path $outDir | Out-Null

Write-Host "compiling $($sources.Count) files -> $outDir"
& javac --release 21 -Xlint:all,-serial -d $outDir @sources
if ($LASTEXITCODE -ne 0) { throw "javac failed with exit $LASTEXITCODE" }
Write-Host 'ok'
