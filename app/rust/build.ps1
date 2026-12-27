param([switch]$HostTests, [string]$Ndk = $env:ANDROID_NDK_HOME)
$ErrorActionPreference = 'Stop'
$root = Split-Path (Split-Path $PSScriptRoot)
$work = Join-Path $root 'build/chiliplayer'
$local = Join-Path $root 'build/toolchain'
$target = Join-Path $work 'cargo-target'
$manifest = Join-Path $PSScriptRoot 'Cargo.toml'
$previous = @{}
function Set-ProcessVariable([string]$Name, [string]$Value) {
    if (!$previous.ContainsKey($Name)) { $previous[$Name] = [Environment]::GetEnvironmentVariable($Name) }
    [Environment]::SetEnvironmentVariable($Name, $Value)
}
function Invoke-Checked([string]$Program, [string[]]$Arguments) {
    & $Program @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Program failed ($LASTEXITCODE)" }
}
try {
    if (Test-Path "$local/cargo/bin/cargo.exe") {
        Set-ProcessVariable CARGO_HOME "$local/cargo"
        Set-ProcessVariable RUSTUP_HOME "$local/rustup"
        Set-ProcessVariable PATH "$local/cargo/bin;$env:PATH"
    }
    $cargo = (Get-Command cargo.exe -ErrorAction Stop).Source
    $common = @('--locked', '--manifest-path', $manifest, '--target-dir', $target)
    if ($HostTests) {
        Invoke-Checked $cargo (@('test','-p','player-core') + $common)
        Invoke-Checked $cargo (@('build','-p','player-jni') + $common)
        $jdk = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { 'C:/Program Files/Android/Android Studio/jbr' }
        . "$root/app/kotlin.ps1"
        $classes = (New-Item -ItemType Directory -Force "$work/bridge-check/classes").FullName
        Get-ChildItem -LiteralPath $classes -Recurse -File -Filter '*.class' | ForEach-Object { Remove-Item -LiteralPath $_.FullName }
        $src = "$root/app/src/car/salt/player"
        Invoke-KotlinCompile $jdk $classes @("$src/RustBridge.kt","$src/PlaybackEnd.kt")
        $cp = "$classes;$(Get-KotlinHome)/lib/kotlin-stdlib.jar"
        Invoke-Checked "$jdk/bin/javac.exe" @('-encoding','UTF-8','--release','8','-cp',$cp,'-d',$classes,
            "$PSScriptRoot/tests/QueueBridgeCheck.java",
            "$PSScriptRoot/tests/QueueFaultCheck.java","$PSScriptRoot/tests/QueueExitCheck.java",
            "$PSScriptRoot/tests/QueueSoakCheck.java","$PSScriptRoot/tests/NextChoiceCheck.java")
        Invoke-Checked "$jdk/bin/java.exe" @('--enable-native-access=ALL-UNNAMED','-Xcheck:jni',"-Djava.library.path=$target/debug",'-cp',$cp,'car.salt.player.QueueBridgeCheck')
        Invoke-Checked "$jdk/bin/java.exe" @('--enable-native-access=ALL-UNNAMED','-Xcheck:jni',"-Djava.library.path=$target/debug",'-cp',$cp,'car.salt.player.NextChoiceCheck')
        $markers = (New-Item -ItemType Directory -Path (Join-Path $classes ([guid]::NewGuid().ToString('N')))).FullName
        Invoke-Checked "$jdk/bin/java.exe" @('--enable-native-access=ALL-UNNAMED','-Xmx96m','-Xcheck:jni',
            "-Djava.library.path=$target/debug",'-cp',$cp,'car.salt.player.QueueSoakCheck',$markers)
        # Each JVM loads exactly one library. The deliberately old fixture never enters rust-libs.
        $old = (New-Item -ItemType Directory -Force "$work/bridge-check/protocol2").FullName
        Invoke-Checked (Get-Command rustc.exe -ErrorAction Stop).Source @('--edition=2021','--crate-type','cdylib',
            '--crate-name','chili_core','-o',"$old/chili_core.dll","$PSScriptRoot/tests/protocol2.rs")
        $previousLib = (New-Item -ItemType Directory -Force "$work/bridge-check/protocol4").FullName
        Invoke-Checked (Get-Command rustc.exe -ErrorAction Stop).Source @('--edition=2021','--crate-type','cdylib',
            '--cfg','protocol4','--crate-name','chili_core','-o',"$previousLib/chili_core.dll","$PSScriptRoot/tests/protocol2.rs")
        foreach ($case in @('missing','protocol2','protocol4','mismatch')) {
            $library = switch ($case) {
                'missing'  { "$work/bridge-check/no-library" }
                'protocol2' { $old }
                'protocol4' { $previousLib }
                'mismatch' { "$target/debug" }
            }
            Invoke-Checked "$jdk/bin/java.exe" @('--enable-native-access=ALL-UNNAMED','-Xcheck:jni',
                "-Djava.library.path=$library",'-cp',$cp,'car.salt.player.QueueFaultCheck',$case)
        }
        # Simulate interruption inside JNI in an isolated desktop JVM only.
        $fixture = (New-Item -ItemType Directory -Force "$classes/native-exit").FullName
        Invoke-Checked (Get-Command rustc.exe -ErrorAction Stop).Source @('--edition=2021','--crate-type','cdylib',
            '--crate-name','chili_core','-o',"$fixture/chili_core.dll","$PSScriptRoot/tests/exit_fixture.rs")
        foreach ($case in @('exit','blocked','recovered','normal-error')) {
            $library = switch ($case) {
                'recovered'    { "$target/debug" }
                'normal-error' { "$classes/no-library" }
                default        { $fixture }
            }
            & {
                # PowerShell 7 may otherwise throw before we can check the deliberate exit.
                $PSNativeCommandUseErrorActionPreference = $false
                & "$jdk/bin/java.exe" --enable-native-access=ALL-UNNAMED -Xcheck:jni "-Djava.library.path=$library" -cp $cp car.salt.player.QueueExitCheck $case $markers
                $expected = if ($case -eq 'exit') { 86 } else { 0 }
                if ($LASTEXITCODE -ne $expected) { throw "JNI $case returned $LASTEXITCODE instead of $expected" }
                if ($case -eq 'exit') { 'OK: isolated JNI exit (86)' }
            }
        }
    } else {
        if (!$Ndk) { $Ndk = $env:ANDROID_NDK_ROOT }
        if (!$Ndk -and (Test-Path "$local/ndk.path")) {
            $Ndk = (Get-Content -Raw -LiteralPath "$local/ndk.path").Trim()
        }
        if (!$Ndk) { throw 'Set ANDROID_NDK_HOME to the NDK directory before building.' }
        $bin = Join-Path $Ndk 'toolchains/llvm/prebuilt/windows-x86_64/bin'
        $clang = (Resolve-Path "$bin/clang.exe").Path
        $targets = @(
            @{ Abi='armeabi-v7a'; Triple='armv7-linux-androideabi'; Clang='armv7a-linux-androideabi23'; Machine='ARM' },
            @{ Abi='arm64-v8a'; Triple='aarch64-linux-android'; Clang='aarch64-linux-android23'; Machine='AArch64' }
        )
        foreach ($spec in $targets) {
            $triple = $spec.Triple
            $prefix = 'CARGO_TARGET_' + $triple.ToUpperInvariant().Replace('-','_')
            Set-ProcessVariable "${prefix}_LINKER" $clang
            Set-ProcessVariable "${prefix}_RUSTFLAGS" "-C link-arg=--target=$($spec.Clang) -C link-arg=-Wl,-z,max-page-size=16384 -C link-arg=-Wl,-soname,libchili_core.so"
            Invoke-Checked $cargo (@('build','--release','-p','player-jni','--target',$triple) + $common)
            $so = "$target/$triple/release/libchili_core.so"
            $header = & "$bin/llvm-readelf.exe" --file-header --dyn-syms --wide $so
            if ($LASTEXITCODE -or !($header -match "Machine:\s+$($spec.Machine)\s*$") -or
                !($header -match 'Java_car_salt_player_RustBridge_protocolVersion$') -or
                !($header -match 'Java_car_salt_player_RustBridge_completionAction$') -or
                !($header -match 'Java_car_salt_player_RustBridge_preview$') -or
                !($header -match 'Java_car_salt_player_RustBridge_navigation$') -or
                !($header -match 'Java_car_salt_player_RustBridge_transition$') -or
                !($header -match 'Java_car_salt_player_RustBridge_reorder$')) {
                throw "Invalid JNI library for $triple"
            }
            $dest = (New-Item -ItemType Directory -Force "$work/rust-libs/$($spec.Abi)").FullName
            Copy-Item -LiteralPath $so -Destination "$dest/libchili_core.so" -Force
            "$($spec.Abi) libchili_core.so $((Get-FileHash $so).Hash)"
        }
    }
} finally {
    foreach ($name in $previous.Keys) { [Environment]::SetEnvironmentVariable($name, $previous[$name]) }
}
