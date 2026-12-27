param(
    [string]$Jdk = 'C:/Program Files/Android/Android Studio/jbr',
    [string]$Sdk = "$HOME/AppData/Local/Android/Sdk",
    [Parameter(Mandatory)][ValidatePattern('^emulator-\d+$')][string]$Serial
)
$ErrorActionPreference='Stop'
$root = (Resolve-Path "$PSScriptRoot/../../..").Path
$Version = (Get-Content -Raw -LiteralPath "$root/app/version.json" | ConvertFrom-Json).name
$adb = "$Sdk/platform-tools/adb.exe"
$classes = "$root/build/chiliplayer/classes"
$android = "$Sdk/platforms/android-36/android.jar"
$tools = "$Sdk/build-tools/35.0.0"
$apk = "$root/dist/ChiliPlayer-$Version.apk"
$run = New-Item -ItemType Directory -Path "$root/build/chiliplayer/android-checks/$([guid]::NewGuid().ToString('N'))" -Force
$bin = (New-Item -ItemType Directory -Path "$run/bin").FullName
function Invoke-Tool([string]$Path,[string[]]$Arguments) {
    & $Path @Arguments
    if($LASTEXITCODE){throw "$Path failed with exit code $LASTEXITCODE"}
}
function Read-DexClasses([string]$Path) {
    $dex="$run/$([IO.Path]::GetFileName($Path)).dex"
    $zip=[IO.Compression.ZipFile]::OpenRead($Path)
    try {
        if(@($zip.Entries | Where-Object FullName -like '*.dex').Count -ne 1){throw 'Expected exactly one dex'}
        [IO.Compression.ZipFileExtensions]::ExtractToFile($zip.GetEntry('classes.dex'),$dex)
    } finally {$zip.Dispose()}
    $descriptors=& "$tools/dexdump.exe" $dex | Select-String "Class descriptor\s+: '([^']+)'"
    if($LASTEXITCODE -or !$descriptors){ throw "Cannot read DEX class list in $Path" }
    $descriptors | ForEach-Object { $_.Matches[0].Groups[1].Value }
}
Invoke-Tool "$Jdk/bin/javac.exe" @('-encoding','UTF-8','--release','8','-proc:none','-classpath',$classes,
    '-d',$bin,"$root/app/rust/tests/QueueBridgeCheck.java","$root/app/rust/tests/NextChoiceCheck.java")
Invoke-Tool "$Jdk/bin/jar.exe" @('cf',"$run/tests.jar",'-C',$bin,'.')
Invoke-Tool "$Jdk/bin/java.exe" @('-cp',"$tools/lib/d8.jar",'com.android.tools.r8.D8','--min-api','23',
    '--lib',$android,'--classpath',$classes,'--output',"$run/checks.jar","$run/tests.jar")
$testClasses = @(Read-DexClasses "$run/checks.jar")
$appClasses = @(Read-DexClasses $apk)
if($testClasses -notcontains 'Lcar/salt/player/QueueBridgeCheck;' -or
   $testClasses -notcontains 'Lcar/salt/player/NextChoiceCheck;' -or
   ($testClasses | Where-Object {$_ -notmatch '^Lcar/salt/player/(QueueBridgeCheck|NextChoiceCheck)(\$.*)?;$' -or $appClasses -contains $_})){
    throw "Unexpected or duplicate definitions in test jar: $testClasses"
}
foreach($class in @('RustBridge','PlaybackEnd','RustBridge$NextChoice','RustBridge$Step')){
    if ($appClasses -notcontains "Lcar/salt/player/$class;"){throw "Missing class $class in $apk"}
}
"Verified $($testClasses.Count) test definitions, $($appClasses.Count) APK classes, no overlap."

# Do not install, launch or access application data. Use a unique emulator scratch directory.
function Read-Property([string]$Property) {
    $value = & $adb -s $Serial shell getprop $Property
    if($LASTEXITCODE){throw "Cannot query $Serial"}
    return ($value -join '').Trim()
}
if((Read-Property ro.kernel.qemu) -ne '1'){throw 'Requires an Android emulator'}
$abi=Read-Property ro.product.cpu.abi
if($abi -notin @('armeabi-v7a','arm64-v8a')){throw "Needs an ARM emulator, got $abi"}
$api=Read-Property ro.build.version.sdk
"Android API $api, $abi, $Version, logs in $run"
$zip=[IO.Compression.ZipFile]::OpenRead($apk)
try {
    $entry=$zip.GetEntry("lib/$abi/libchili_core.so")
    if(!$entry){throw 'No matching Rust library in APK'}
    [IO.Compression.ZipFileExtensions]::ExtractToFile($entry,"$run/libchili_core.so")
} finally {$zip.Dispose()}
$remote="/data/local/tmp/chili-jni-$($run.Name)"
Invoke-Tool $adb @('-s',$Serial,'shell',"mkdir $remote && echo ready") | Tee-Object -Variable response
if(!($response -match '^ready')){throw 'Emulator scratch directory not created'}
foreach($file in @($apk,"$run/checks.jar","$run/libchili_core.so")){
    Invoke-Tool $adb @('-s',$Serial,'push',$file,"$remote/")
}
$cmd="CLASSPATH=$remote/checks.jar:$remote/ChiliPlayer-$Version.apk LD_LIBRARY_PATH=$remote/:" +
    $(if ($abi -eq 'arm64-v8a') { '/system/lib64:/vendor/lib64' } else { '/system/lib:/vendor/lib' })
foreach($test in @('NextChoiceCheck','QueueBridgeCheck')){
    $result=& $adb -s $Serial shell "$cmd app_process / car.salt.player.$test && echo CHILI_TEST_PASSED"
    $exit=$LASTEXITCODE
    $result | Tee-Object -FilePath "$run/$test.log"
    if($exit -or !($result -match '^CHILI_TEST_PASSED') -or !($result -match '^OK:')){
        throw "Emulator test failed: $test"
    }
}
Get-FileHash -LiteralPath $apk,"$run/checks.jar","$run/libchili_core.so" |
    ForEach-Object { "$($_.Hash)  $($_.Path)" } | Tee-Object -FilePath "$run/sha256.txt"
