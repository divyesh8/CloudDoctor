# Compiles engine, then probe. No dependencies, no build tool -- javac only.
# --release 21 so artifacts run on any JDK 21+, even though we build on newer.

$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot

$engineSrc = Get-ChildItem (Join-Path $root 'engine\src') -Recurse -Filter '*.java' |
             ForEach-Object { $_.FullName }
if (-not $engineSrc) { throw 'no java sources under engine\src' }
$engineOut = Join-Path $root 'out\engine'
New-Item -ItemType Directory -Force -Path $engineOut | Out-Null
Write-Host "compiling engine: $($engineSrc.Count) files"
& javac --release 21 -Xlint:all,-serial -d $engineOut @engineSrc
if ($LASTEXITCODE -ne 0) { throw "javac failed for engine (exit $LASTEXITCODE)" }

$probeSrc = Get-ChildItem (Join-Path $root 'probe\src') -Recurse -Filter '*.java' |
            ForEach-Object { $_.FullName }
if (-not $probeSrc) { throw 'no java sources under probe\src' }
$probeOut = Join-Path $root 'out\probe'
New-Item -ItemType Directory -Force -Path $probeOut | Out-Null
Write-Host "compiling probe: $($probeSrc.Count) files"
& javac --release 21 -Xlint:all,-serial -cp $engineOut -d $probeOut @probeSrc
if ($LASTEXITCODE -ne 0) { throw "javac failed for probe (exit $LASTEXITCODE)" }

Write-Host 'ok'
