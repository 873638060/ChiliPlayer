param([string]$Ndk=$env:ANDROID_NDK_HOME)
$ErrorActionPreference='Stop'
$root=Split-Path (Split-Path (Split-Path $PSScriptRoot))
if(!$Ndk){$Ndk=$env:ANDROID_NDK_ROOT}
if(!$Ndk){$Ndk=(Get-Content -Raw -LiteralPath "$root/build/toolchain/ndk.path").Trim()}
$llvm="$Ndk/toolchains/llvm/prebuilt/windows-x86_64"

function Read-AndroidSymbols([string]$Path) {
    $lines=& "$llvm/bin/llvm-readelf.exe" --dyn-syms --dynamic --wide $Path
    if($LASTEXITCODE){throw "Cannot read $Path"}
    return $lines
}

# Compare the Rust library's mandatory imports against the NDK's API 23 stubs.
# An optional weak reference is reported separately. This does not run the loader.
foreach($target in @(
    @{Abi='armeabi-v7a';Triple='arm-linux-androideabi'},
    @{Abi='arm64-v8a';Triple='aarch64-linux-android'}
)){
    $abi=$target.Abi
    $library=Read-AndroidSymbols "$root/build/chiliplayer/rust-libs/$abi/libchili_core.so"
    $needed=@(foreach($line in $library){
        if($line -match '\(NEEDED\).*\[([\w.+-]+)\]'){$Matches[1]}
    })
    if(!$needed.Count){throw "No NDK dependencies found for $abi"}
    $symbols=[Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    foreach($name in $needed){
        $exports=Read-AndroidSymbols "$llvm/sysroot/usr/lib/$($target.Triple)/23/$name"
        foreach($line in $exports){
            if($line -match '\s(?:GLOBAL|WEAK)\s+DEFAULT\s+(?:\d+|ABS)\s+(\S+)'){
                $symbol=$Matches[1]
                if($symbol.Contains('@@')){[void]$symbols.Add($symbol.Split('@')[0])}
                [void]$symbols.Add($symbol.Replace('@@','@'))
            }
        }
    }
    $count=0
    $weak=@()
    foreach($line in $library){
        if($line -notmatch '\s(GLOBAL|WEAK)\s+DEFAULT\s+UND\s+(\S+)'){continue}
        $symbol=$Matches[2]
        if($Matches[1] -eq 'WEAK'){$weak+=$symbol;continue}
        if(!$symbols.Contains($symbol)){throw "Missing API 23 import for $abi - $symbol"}
        $count++
    }
    if(!$count){throw "No strong imports found for $abi"}
    "$abi API 23 OK - $count mandatory imports, libraries $($needed -join ', '), optional $($weak -join ', ')"
}
