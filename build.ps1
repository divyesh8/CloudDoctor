# Compiles engine, then cli, probe and tests. No dependencies, no build tool.
# --release 21 so artifacts run on any JDK 21+, even though we build on newer.
#
# Deliberately straight-line rather than factored into a function: a helper that
# splatted arguments mangled javac's -cp. Build scripts are not where cleverness
# pays.

$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$engineOut = Join-Path $root 'out\engine'
$cliOut    = Join-Path $root 'out\cli'
$probeOut  = Join-Path $root 'out\probe'
$testOut   = Join-Path $root 'out\test'

New-Item -ItemType Directory -Force -Path $engineOut, $cliOut, $probeOut, $testOut | Out-Null

$engineSrc = (Get-ChildItem (Join-Path $root 'engine\src') -Recurse -Filter '*.java').FullName
Write-Host "compiling engine: $($engineSrc.Count) files"
& javac --release 21 -Xlint:all,-serial -d $engineOut $engineSrc
if ($LASTEXITCODE -ne 0) { throw "javac failed for engine (exit $LASTEXITCODE)" }

$cliSrc = (Get-ChildItem (Join-Path $root 'cli\src') -Recurse -Filter '*.java').FullName
Write-Host "compiling cli: $($cliSrc.Count) files"
& javac --release 21 -Xlint:all,-serial -cp $engineOut -d $cliOut $cliSrc
if ($LASTEXITCODE -ne 0) { throw "javac failed for cli (exit $LASTEXITCODE)" }

$probeSrc = (Get-ChildItem (Join-Path $root 'probe\src') -Recurse -Filter '*.java').FullName
Write-Host "compiling probe: $($probeSrc.Count) files"
& javac --release 21 -Xlint:all,-serial -cp $engineOut -d $probeOut $probeSrc
if ($LASTEXITCODE -ne 0) { throw "javac failed for probe (exit $LASTEXITCODE)" }

$testSrc = (Get-ChildItem (Join-Path $root 'test\src') -Recurse -Filter '*.java').FullName
Write-Host "compiling test: $($testSrc.Count) files"
& javac --release 21 -Xlint:all,-serial -cp $engineOut -d $testOut $testSrc
if ($LASTEXITCODE -ne 0) { throw "javac failed for test (exit $LASTEXITCODE)" }

Write-Host 'ok'
