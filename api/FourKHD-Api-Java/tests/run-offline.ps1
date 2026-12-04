# Uses already cached dependencies and the Kotlin compiler; never starts Gradle.
param(
    [string]$CacheRoot = "$env:USERPROFILE/.gradle/caches/modules-2/files-2.1",
    [string]$OutputDirectory = "$env:LOCALAPPDATA/Temp/opencode/fourkhd-offline-tests"
)
$ErrorActionPreference = 'Stop'
function Find-Jar($Group, $Artifact, $Version) {
    $jar = Get-ChildItem "$CacheRoot/$Group/$Artifact/$Version" -Recurse -Filter *.jar | Select-Object -First 1
    if (-not $jar) { throw "Missing cached dependency: $Group/$Artifact/$Version" }
    return $jar.FullName
}
$compilerJars = @(
    (Find-Jar 'org.jetbrains.kotlin' 'kotlin-compiler-embeddable' '2.2.21')
    (Find-Jar 'org.jetbrains.kotlin' 'kotlin-stdlib' '2.2.21')
    (Find-Jar 'org.jetbrains.kotlin' 'kotlin-script-runtime' '2.2.21')
    (Find-Jar 'org.jetbrains.kotlin' 'kotlin-reflect' '1.6.10')
    (Find-Jar 'org.jetbrains.kotlin' 'kotlin-daemon-embeddable' '2.2.21')
    (Find-Jar 'org.jetbrains.kotlinx' 'kotlinx-coroutines-core-jvm' '1.8.0')
    (Find-Jar 'org.jetbrains' 'annotations' '13.0')
)
$runtimeJars = @(
    (Find-Jar 'org.jetbrains.kotlin' 'kotlin-stdlib' '2.2.21')
    (Find-Jar 'com.squareup.okhttp3' 'okhttp-jvm' '5.3.2')
    (Find-Jar 'com.squareup.okhttp3' 'logging-interceptor' '5.3.2')
    (Find-Jar 'com.squareup.okio' 'okio-jvm' '3.16.4')
    (Find-Jar 'com.google.code.gson' 'gson' '2.10.1')
    (Find-Jar 'org.jsoup' 'jsoup' '1.18.3')
    (Find-Jar 'org.jetbrains' 'annotations' '13.0')
)
$projectRoot = Split-Path $PSScriptRoot -Parent
$sources = Get-ChildItem "$projectRoot/src/main/kotlin", "$projectRoot/src/test/kotlin" -Recurse -Filter *.kt | Select-Object -ExpandProperty FullName
New-Item -ItemType Directory -Force $OutputDirectory | Out-Null
& java -cp ($compilerJars -join ';') org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 17 -classpath ($runtimeJars -join ';') -d $OutputDirectory @sources
if ($LASTEXITCODE -ne 0) { throw 'Kotlin compilation failed' }
& java -cp (($runtimeJars + $OutputDirectory) -join ';') com.fourkhd.OfflineRegressionTest
if ($LASTEXITCODE -ne 0) { throw 'Offline regression checks failed' }
