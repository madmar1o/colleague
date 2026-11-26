# Fast local red-green loop for the pure-Java tests of the core bundle: no
# Tycho, no workbench target, plain javac plus a minimal JUnit launcher. The
# canonical gate stays `mvnw.cmd -B clean verify`; this only shortens the
# feedback loop while editing chat, llm and agent rules. Tests that need the
# workbench (preferences, jobs, registry) cannot run here by design.
#
# Usage: tools\ci\quick_test.ps1            # compile core + all tests, run
#        tools\ci\quick_test.ps1 -ChatOnly # only the chat package
param(
    [switch]$ChatOnly
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
Set-Location $root
$out = Join-Path $root 'out\quicktest'
New-Item -ItemType Directory -Force -Path "$out\classes", "$out\test-classes", "$out\launcher" | Out-Null

# Classpath: JUnit from the local m2 mirror plus the p2 bundles the core code
# compiles against (gson, equinox, the Eclipse runtime jars Tycho cached).
$m2 = Join-Path $env:USERPROFILE '.m2\repository'
$cp = @(
    (Get-ChildItem "$m2\org\junit" -Recurse -Filter '*.jar' -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -notmatch 'sources|javadoc' } | ForEach-Object { $_.FullName })
    (Get-ChildItem "$m2\org\opentest4j", "$m2\org\apiguardian" -Recurse -Filter '*.jar' -ErrorAction SilentlyContinue | ForEach-Object { $_.FullName })
    (Get-ChildItem "$m2\p2\osgi\bundle" -Recurse -Filter '*.jar' -ErrorAction SilentlyContinue | ForEach-Object { $_.FullName })
    (Get-ChildItem "$m2\.cache\tycho" -Recurse -Include 'org.eclipse.core.runtime_*.jar', 'org.eclipse.core.jobs_*.jar', 'org.eclipse.equinox.registry_*.jar', 'org.eclipse.equinox.preferences_*.jar' -ErrorAction SilentlyContinue | ForEach-Object { $_.FullName })
)
if ($cp.Count -eq 0) { throw "no test classpath found under $m2" }
$cpText = $cp -join ';'

# javac and java read their arguments from argfiles: the classpath alone is
# long enough to overflow the Windows command line. One option and its value
# per line, the value quoted because the workspace path contains spaces, and
# the separators written as slashes so no backslash quoting is needed.
function Write-CpArgFile {
    param([string]$name, [string]$cp)
    $file = Join-Path $env:TEMP $name
    Set-Content -Path $file -Value @('-cp', ([char]34 + ($cp -replace '\\', '/') + [char]34)) -Encoding ascii
    return $file
}
function Write-SourcesArgFile {
    param([string]$name, [string]$dir)
    $file = Join-Path $env:TEMP $name
    Get-ChildItem $dir -Recurse -Filter '*.java' |
        ForEach-Object { [char]34 + ($_.FullName -replace '\\', '/') + [char]34 } |
        Set-Content -Path $file -Encoding ascii
    return $file
}

$coreCp = Write-CpArgFile 'quicktest_cp_core.txt' $cpText
$coreSrc = Write-SourcesArgFile 'quicktest_core_sources.txt' 'bundles\com.mad.edt.colleague\src'
& javac -nowarn -encoding UTF-8 -d "$out\classes" "@$coreCp" "@$coreSrc" 2>&1 | Select-Object -First 20
if ($LASTEXITCODE -ne 0) { throw 'core compile failed' }

$testRoot = 'bundles\com.mad.edt.colleague.tests\src'
$testDir = if ($ChatOnly) { "$testRoot\com\mad\edt\colleague\chat" } else { $testRoot }
$testCp = Write-CpArgFile 'quicktest_cp_test.txt' ($cpText + ';' + $out + '\classes')
$testSrc = Write-SourcesArgFile 'quicktest_test_sources.txt' $testDir
& javac -nowarn -encoding UTF-8 -d "$out\test-classes" "@$testCp" "@$testSrc" 2>&1 | Select-Object -First 20
if ($LASTEXITCODE -ne 0) { throw 'test compile failed' }

# Non-Java resources the tests read from the classpath (canonical case tables).
$srcRoot = (Resolve-Path $testRoot).Path
Get-ChildItem $testRoot -Recurse | Where-Object { -not $_.PSIsContainer -and $_.Extension -ne '.java' } | ForEach-Object {
    $dst = Join-Path "$out\test-classes" $_.FullName.Substring($srcRoot.Length + 1)
    New-Item -ItemType Directory -Force -Path (Split-Path $dst) | Out-Null
    Copy-Item $_.FullName $dst -Force
}

& javac -nowarn -encoding UTF-8 -d "$out\launcher" "@$coreCp" 'tools\ci\QuickTestLauncher.java' 2>&1 | Select-Object -First 10
if ($LASTEXITCODE -ne 0) { throw 'launcher compile failed' }

$runCp = Write-CpArgFile 'quicktest_cp_run.txt' ($cpText + ';' + $out + '\classes;' + $out + '\test-classes;' + $out + '\launcher')
& java "@$runCp" QuickTestLauncher "$out\test-classes"
exit $LASTEXITCODE
