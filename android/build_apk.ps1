# Packages the Android app without Gradle: SDL's Java glue + libSDL2.so + libmain.so -> a signed debug APK.
#
#   powershell -ExecutionPolicy Bypass -File android\build_apk.ps1 [-Game ffx] [-Install]
#
# Needs: build\android-<game>\libmain.so and sdl2\libSDL2.so (configure with -DPS2_SDL2_SOURCE=..., ninja main SDL2),
# the Android SDK (platforms;android-35, build-tools;35.0.0), the NDK (llvm-strip) and a JDK.
param(
    [string]$Game = 'ffx',
    [string]$Sdk = 'F:\Android\Sdk',
    [string]$Jdk = 'F:\Tools\jdk-21',
    [string]$Sdl = 'F:\FFX-Android\third_party\SDL2-2.32.10',
    # A folder of extra native libraries to carry as they are, such as the compiler a test build of the app without game code runs
    # (libffxcc_clang.so, libffxcc_lld.so and the libraries they need; host/android_main.cpp, build_game_code).
    [string]$ExtraLibs = '',
    # What that compiler reads: a folder with resource/ (clang's own headers and runtime libraries) and sysroot/ (the NDK's headers
    # and, in usr/lib/aarch64-linux-android/33, crt*_so.o, libc, libdl and libm). Packed with the runtime's headers into
    # assets/ffxbuild.tar, which the app unpacks before it builds the game code. The generated game code is never in the APK.
    [string]$CompilerFiles = '',
    # With -CompilerFiles: the app translates the game's program from the player's disc itself (host/android_main.cpp,
    # translate_from_disc), so it needs nothing but the disc. The archive gets src/game: entries.txt, the program's entry points as the
    # translator used them for generated\ffx (with those the captured code windows call; the translator writes it, analysing only),
    # and toggles.txt, the switched instructions. Both are addresses and patch words, no code of the game; build\tools\eerecomp.exe
    # and games\ffx (the folder port.sh made) must be there. assets/ffxbuild.id names the archive, so a new one is translated again.
    [switch]$Translate,
    [switch]$Install
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$bt = Join-Path $Sdk 'build-tools\35.0.0'
$jar = Join-Path $Sdk 'platforms\android-35\android.jar'
$ndk = Get-ChildItem (Join-Path $Sdk 'ndk') | Sort-Object Name | Select-Object -Last 1
$strip = Join-Path $ndk.FullName 'toolchains\llvm\prebuilt\windows-x86_64\bin\llvm-strip.exe'
$native = Join-Path $root "build\android-$Game"
$out = Join-Path $root "build\apk-$Game"
$env:JAVA_HOME = $Jdk
$env:Path = "$Jdk\bin;$env:Path"

function Invoke-Tool([string]$exe, [string[]]$arguments) {
    & $exe @arguments
    if ($LASTEXITCODE -ne 0) { throw "$([IO.Path]::GetFileName($exe)) failed ($LASTEXITCODE)" }
}

if ($Translate -and -not $CompilerFiles) { throw '-Translate needs -CompilerFiles' }
foreach ($f in "$native\libmain.so", "$native\sdl2\libSDL2.so", $jar, "$bt\aapt2.exe") {
    if (-not (Test-Path $f)) { throw "missing: $f" }
}
if (Test-Path $out) { Remove-Item -Recurse -Force $out }
New-Item -ItemType Directory -Force "$out\classes", "$out\dex", "$out\apk\lib\arm64-v8a" | Out-Null

Write-Host '== Java: SDL glue'
$java = @(Get-ChildItem "$Sdl\android-project\app\src\main\java\org\libsdl\app\*.java") + @(Get-ChildItem -Recurse "$PSScriptRoot\java" -Filter *.java) | ForEach-Object FullName
Invoke-Tool "$Jdk\bin\javac.exe" (@('-nowarn', '--release', '11', '-classpath', $jar, '-d', "$out\classes") + $java)
# one jar for d8: a list of every class file outgrows cmd's command line
Invoke-Tool "$Jdk\bin\jar.exe" @('--create', '--file', "$out\classes.jar", '-C', "$out\classes", '.')
Invoke-Tool "$bt\d8.bat" @('--release', '--min-api', '33', '--lib', $jar, '--output', "$out\dex", "$out\classes.jar")

Write-Host '== manifest and resources'
# android\res: the launcher icon (mipmap-anydpi-v26/ic_launcher.xml, the adaptive icon; mipmap-*/ic_launcher.png, 48 to 192 pixels, for launchers without)
# and values/styles.xml (SetupActivity's see-through theme; --auto-add-overlay lets the overlay bring resources of its own)
Invoke-Tool "$bt\aapt2.exe" @('compile', '--dir', "$PSScriptRoot\res", '-o', "$out\res.zip")
Invoke-Tool "$bt\aapt2.exe" @('link', '-o', "$out\base.apk", '-I', $jar, '--manifest', "$PSScriptRoot\AndroidManifest.xml",
    '-R', "$out\res.zip", '--auto-add-overlay', '--min-sdk-version', '33', '--target-sdk-version', '33')

Write-Host '== native libraries'
Invoke-Tool $strip @('-o', "$out\apk\lib\arm64-v8a\libmain.so", "$native\libmain.so")
Invoke-Tool $strip @('-o', "$out\apk\lib\arm64-v8a\libSDL2.so", "$native\sdl2\libSDL2.so")
if ($ExtraLibs) {
    foreach ($lib in Get-ChildItem -File "$ExtraLibs\lib*.so") { Copy-Item $lib.FullName "$out\apk\lib\arm64-v8a\$($lib.Name)" }
}
if ($CompilerFiles) {
    Write-Host '== build inputs: compiler files and runtime headers'
    # a plain ustar archive (files and folders only): host/android_main.cpp, unpack_build_kit, reads that and nothing more
    $kit = "$out\kit"
    New-Item -ItemType Directory -Force "$kit\src", "$out\apk\assets" | Out-Null
    Copy-Item -Recurse $CompilerFiles "$kit\cc"
    Copy-Item -Recurse "$root\runtime\include" "$kit\src\include"
    if ($Translate) {
        $ported = "$root\games\ffx"  # (not $game: PowerShell's names ignore case, and $Game is the parameter)
        $eerecomp = "$root\build\tools\eerecomp.exe"
        foreach ($f in $eerecomp, "$ported\disc\SLUS_203.12", "$ported\entries.txt") {
            if (-not (Test-Path $f)) { throw "missing: $f" }
        }
        New-Item -ItemType Directory -Force "$kit\src\game" | Out-Null
        $translation = @("$ported\disc\SLUS_203.12", '--entries', "$ported\entries.txt", '--entries-out', "$kit\src\game\entries.txt")
        if (Test-Path "$ported\overlays") { $translation += @('--overlays', "$ported\overlays") }
        if (Test-Path "$ported\toggles.txt") {
            $translation += @('--toggles', "$ported\toggles.txt")
            Copy-Item "$ported\toggles.txt" "$kit\src\game\toggles.txt"
        }
        Invoke-Tool $eerecomp $translation
    }
    Invoke-Tool "$env:SystemRoot\System32\tar.exe" @('--format', 'ustar', '-cf', "$out\apk\assets\ffxbuild.tar", '-C', $kit, 'cc', 'src')
    if ($Translate) {
        $hash = (Get-FileHash -Algorithm SHA256 "$out\apk\assets\ffxbuild.tar").Hash.ToLowerInvariant()
        [IO.File]::WriteAllText("$out\apk\assets\ffxbuild.id", "$hash`n")
    }
}
Copy-Item "$out\dex\classes.dex" "$out\apk\classes.dex"

Write-Host '== zip, align, sign'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [IO.Compression.ZipFile]::Open("$out\base.apk", 'Update')
try {
    foreach ($file in Get-ChildItem -Recurse -File "$out\apk") {
        $entry = $file.FullName.Substring("$out\apk\".Length).Replace('\', '/')
        [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $file.FullName, $entry, 'Optimal') | Out-Null
    }
} finally { $zip.Dispose() }
Invoke-Tool "$bt\zipalign.exe" @('-P', '16', '-f', '4', "$out\base.apk", "$out\aligned.apk")

$keystore = Join-Path $PSScriptRoot 'debug.keystore'
if (-not (Test-Path $keystore)) {
    Invoke-Tool "$Jdk\bin\keytool.exe" @('-genkeypair', '-keystore', $keystore, '-storepass', 'android', '-keypass', 'android',
        '-alias', 'androiddebugkey', '-keyalg', 'RSA', '-keysize', '2048', '-validity', '10000', '-dname', 'CN=Android Debug,O=Android,C=US')
}
# FFX's app is "FFX Dual" (its label in AndroidManifest.xml), so its APK is build\ffx-dual.apk.
$apkName = if ($Game -eq 'ffx') { 'ffx-dual' } else { "ps2native-$Game" }
$apk = Join-Path $root "build\$apkName.apk"
Invoke-Tool "$bt\apksigner.bat" @('sign', '--ks', $keystore, '--ks-pass', 'pass:android', '--out', $apk, "$out\aligned.apk")
Write-Host ("built {0} ({1:0.0} MB)" -f $apk, ((Get-Item $apk).Length / 1MB))

if ($Install) {
    $adb = Join-Path $Sdk 'platform-tools\adb.exe'
    Invoke-Tool $adb @('install', '-r', $apk)
}
