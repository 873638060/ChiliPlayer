# Share a single compiler / standard library between the APK and desktop JNI checks.
function Get-KotlinHome {
    $homeDir = if ($env:KOTLIN_HOME) { $env:KOTLIN_HOME } else { 'C:/Program Files/Android/Android Studio/plugins/Kotlin/kotlinc' }
    foreach ($jar in 'kotlin-compiler.jar','kotlin-stdlib.jar') {
        if (!(Test-Path -LiteralPath "$homeDir/lib/$jar")) { throw "Missing $jar. Set KOTLIN_HOME to a kotlinc installation." }
    }
    return $homeDir
}

function Invoke-KotlinCompile([string]$Jdk, [string]$Classes, [string[]]$Sources, [string]$AndroidJar='') {
    $compiler = Get-KotlinHome
    $options = @('-no-stdlib','-no-reflect','-jvm-target','1.8','-jvm-default','no-compatibility')
    $classpath = "$Classes;$compiler/lib/kotlin-stdlib.jar"
    if ($AndroidJar) {
        # The APK must see Android APIs, never the build machine's JDK classes.
        # Build Tools 35 R8 reads Kotlin metadata through 2.1.
        $options += @('-no-jdk','-language-version','2.1','-api-version','2.1')
        $classpath = "$AndroidJar;$classpath"
    }
    if (!$Sources.Count) { throw 'No Kotlin source files' }
    & "$Jdk/bin/java.exe" '-Xmx2g' '-XX:TieredStopAtLevel=1' '-Dfile.encoding=UTF-8' -cp "$compiler/lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler @options -classpath $classpath -d $Classes @Sources
    if ($LASTEXITCODE) { throw 'Kotlin compilation failed' }
}
