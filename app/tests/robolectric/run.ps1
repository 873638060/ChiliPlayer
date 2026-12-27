# Desktop-only regression tests. Reads existing app build output and local dependency caches.
param(
    [string]$Jdk = 'C:/Program Files/Android/Android Studio/jbr',
    [string]$Sdk = "$HOME/AppData/Local/Android/Sdk",
    [string]$GradleCache = "$HOME/.gradle/caches/modules-2/files-2.1",
    [string]$MavenRepo = "$HOME/.m2/repository",
    [switch]$Native
)
$ErrorActionPreference = 'Stop'
$project = (Resolve-Path "$PSScriptRoot/../../..").Path.Replace('\','/')
$version = (Get-Content -LiteralPath "$project/app/version.json" -Raw | ConvertFrom-Json).name
$apk = "$project/dist/ChiliPlayer-$version.apk"
$production = "$project/build/chiliplayer/classes"
$android = "$Sdk/platforms/android-36/android.jar"
foreach ($file in @($apk, "$production/car/salt/player/Deck.class", $android, "$Jdk/bin/javac.exe")) {
    if (!(Test-Path -LiteralPath $file)) { throw "Missing build output or tool: $file" }
}
$work = "$project/build/robolectric"
if ($Native) {
    $work += '-native'
    $nativeDir = "$project/build/chiliplayer/cargo-target/debug"
    if (!(Test-Path -LiteralPath "$nativeDir/chili_core.dll")) {
        throw 'Run app/rust/build.ps1 -HostTests first to build the desktop JNI library.'
    }
}
$classes = (New-Item -ItemType Directory -Force "$work/classes").FullName
$meta = (New-Item -ItemType Directory -Force "$classes/com/android/tools").FullName
$runtime = (New-Item -ItemType Directory -Force "$work/runtime").FullName

function Write-TestProperties([string]$Path, [string[]]$Lines) {
    # Java Properties.load(InputStream) accepts escaped Unicode in project and user paths.
    $Lines | ForEach-Object {
        [regex]::Replace($_, '[^\x00-\x7f]', { param($m) '\u{0:x4}' -f [int][char]$m.Value })
    } | Set-Content -LiteralPath $Path -Encoding ASCII
}

# Pin versions to avoid picking up unrelated IDE or project dependencies.
$modules = @(
    'org.robolectric/nativeruntime-dist-compat/1.0.19',
    'org.ow2.asm/asm/9.10.1', 'org.ow2.asm/asm-commons/9.10.1', 'org.ow2.asm/asm-tree/9.10.1',
    'org.ow2.asm/asm-analysis/9.9', 'org.ow2.asm/asm-util/9.9',
    'javax.inject/javax.inject/1', 'javax.annotation/javax.annotation-api/1.3.2',
    'org.bouncycastle/bcprov-jdk18on/1.85', 'org.conscrypt/conscrypt-openjdk-uber/2.6.2',
    'org.yaml/snakeyaml/2.6', 'com.google.testparameterinjector/test-parameter-injector/1.22',
    'com.google.guava/failureaccess/1.0.3', 'com.google.guava/guava/33.4.0-jre',
    'com.google.auto.value/auto-value-annotations/1.11.1', 'org.jspecify/jspecify/1.0.0',
    'com.ibm.icu/icu4j/78.3', 'com.almworks.sqlite4java/sqlite4java/1.0.392',
    'junit/junit/4.13.2', 'org.hamcrest/hamcrest-core/1.3', 'org.jetbrains.kotlin/kotlin-stdlib/2.4.10',
    'androidx.test/monitor/1.8.0', 'androidx.test.espresso/espresso-idling-resource/3.7.0'
)
foreach ($module in @('annotations','junit','nativeruntime','pluginapi','resources','robolectric',
                       'sandbox','shadowapi','shadows-framework','utils','utils-reflector')) {
    $modules += "org.robolectric/$module/4.17"
}
Add-Type -AssemblyName System.IO.Compression.FileSystem
$deps = foreach ($id in $modules) {
    $group,$name,$v = $id.Split('/')
    $ext = if ($group.StartsWith('androidx.')) { 'aar' } else { 'jar' }
    $artifact = @(Get-ChildItem -LiteralPath "$GradleCache/$id" -Recurse -File -Filter "$name-$v.$ext")
    if ($artifact.Count -ne 1) { throw "Expected one cached dependency: $id" }
    if ($ext -eq 'jar') { $artifact[0].FullName; continue }
    $zip = [IO.Compression.ZipFile]::OpenRead($artifact[0].FullName)
    $dest = "$work/$name-$v.jar"
    try { [IO.Compression.ZipFileExtensions]::ExtractToFile($zip.GetEntry('classes.jar'),$dest,$true) }
    finally { $zip.Dispose() }
    $dest
}

# Resolve the two simulated SDKs only from explicit paths. No Maven resolver or device needed.
$frameworks = foreach ($v in @('6.0.1_r3-robolectric-r1-i7','9-robolectric-4913185-2-i7','16-robolectric-13921718-i7')) {
    $path = "$MavenRepo/org/robolectric/android-all-instrumented/$v/android-all-instrumented-$v.jar"
    (Resolve-Path -LiteralPath $path).Path.Replace('\','/')
}
$map = "$work/robolectric-deps.properties"
$properties = $frameworks | ForEach-Object {
    $v = Split-Path (Split-Path $_) -Leaf
    "org.robolectric\:android-all-instrumented\:$v=$_"
}
Write-TestProperties $map $properties
Write-TestProperties "$meta/test_config.properties" @(
    "android_resource_apk=$apk", "android_merged_manifest=$project/app/AndroidManifest.xml",
    "android_custom_package=car.salt.player", "android_merged_assets=$project/app/assets")

$tests = if ($Native) {
    # Reuse the audio and journal shadows, but never run missing-library tests here.
    @('QueueFallbackTest','QueueNativeTest')
} else {
    @('FolderGrantTest','QueueRestoreTest','QueueFallbackTest','PlaybackInterruptionTest','SoftPlayerEndTest',
      'QueueStrategyTest','QueueStartupTest','CheckpointRecoveryTest','HomeNullabilityTest')
}
$sources = @($tests | ForEach-Object { "$PSScriptRoot/$_.java" })
$cp = (@($production,$classes) + $deps) -join ';'
& "$Jdk/bin/javac.exe" -encoding UTF-8 -cp "$cp;$android" -d $classes @sources
if ($LASTEXITCODE) { throw 'Test compilation failed' }
function Invoke-QueueRegression([string]$LibraryPath, [string[]]$TestClasses) {
    & "$Jdk/bin/java.exe" '--enable-native-access=ALL-UNNAMED' '-XX:TieredStopAtLevel=1' "-Duser.home=$runtime" "-Djava.io.tmpdir=$runtime" `
        "-Djava.library.path=$LibraryPath" "-Drobolectric-deps.properties=$map" '-Drobolectric.offline=true' `
        '-Dfile.encoding=UTF-8' -cp "$cp;$($frameworks[-1])" org.junit.runner.JUnitCore @TestClasses |
        Tee-Object -Variable results
    if ($LASTEXITCODE) { throw "Offline regression failed ($LASTEXITCODE)" }
    if (!($results -match '^OK \([1-9][0-9]* tests?\)')) { throw "No completed tests for $TestClasses" }
}
if ($Native) {
    # JNI libraries belong to a class loader. Each Robolectric SDK gets a fresh JVM.
    foreach ($api in @(23,28)) {
        "Running desktop JNI with Robolectric API $api"
        Invoke-QueueRegression $nativeDir ('car.salt.player.QueueNativeTest$Api' + $api)
    }
} else {
    Invoke-QueueRegression "$work/no-library" @($tests | ForEach-Object { "car.salt.player.$_" })
}
