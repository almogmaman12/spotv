param(
    [string]$Abi = 'armeabi-v7a',
    [string]$NdkVersion = '29.0.13846066',
    [string]$Cmake,
    [string]$Ninja
)
$ErrorActionPreference = 'Stop'
if ($Abi -notin @('armeabi-v7a','arm64-v8a','x86','x86_64')) { throw 'Unsupported ABI' }
$repo = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..\..')).Path
if ((git -C $repo branch --show-current).Trim() -ne 'radio-edition') { throw 'Use the radio-edition checkout' }
$toolRoot = Join-Path $env:TEMP 'spotv-radio-native-tools-v1'
$src = Join-Path $toolRoot 'chromaprint'
if (!$Cmake) { $Cmake = Join-Path $toolRoot 'python\cmake\data\bin\cmake.exe' }
if (!$Ninja) { $Ninja = Join-Path $toolRoot 'python\bin\ninja.exe' }
foreach($p in @($Cmake,$Ninja)) {
    if (!(Test-Path -LiteralPath $p)) { throw "Provide installed CMake and Ninja paths: $p" }
}
$ndk = Join-Path $env:LOCALAPPDATA "Android\Sdk\ndk\$NdkVersion"
if (!(Test-Path -LiteralPath "$ndk\build\cmake\android.toolchain.cmake")) { throw 'Android NDK not installed' }
if (!(Test-Path -LiteralPath $src)) {
    git clone --depth 1 --branch v1.5.1 https://github.com/acoustid/chromaprint.git $src
    if($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}
if ((git -C $src rev-parse HEAD).Trim() -ne '5c3be6803856f25b11d1d704bac56e733b4fc997') { throw 'Unexpected Chromaprint revision' }
$kiss = Join-Path $toolRoot 'kissfft'
if (!(Test-Path -LiteralPath $kiss)) {
    git clone --depth 1 --branch 131.1.0 https://github.com/mborgerding/kissfft.git $kiss
    if($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}
if ((git -C $kiss rev-parse HEAD).Trim() -ne '8f47a67f595a6641c566087bf5277034be64f24d') { throw 'Unexpected KissFFT revision' }
# Chromaprint 1.5.1 expects the real-FFT pair under tools, where old KissFFT releases stored it.
foreach($name in @('kiss_fftr.c','kiss_fftr.h')) {
    Copy-Item -LiteralPath (Join-Path $kiss $name) -Destination (Join-Path $kiss ('tools\'+$name)) -Force
}
$build = Join-Path $repo "app\build\radio-native\$Abi"
$out = Join-Path $repo "app\build\generated\radioFingerprints\jniLibs\$Abi"
New-Item -ItemType Directory -Path $out -Force | Out-Null
& $Cmake -S $src -B $build -G Ninja "-DCMAKE_MAKE_PROGRAM=$Ninja" "-DCMAKE_TOOLCHAIN_FILE=$ndk\build\cmake\android.toolchain.cmake" "-DANDROID_ABI=$Abi" -DANDROID_PLATFORM=29 -DANDROID_STL=c++_static -DCMAKE_BUILD_TYPE=Release -DCMAKE_POSITION_INDEPENDENT_CODE=ON -DBUILD_SHARED_LIBS=OFF -DBUILD_TESTS=OFF -DBUILD_TOOLS=OFF -DFFT_LIB=kissfft "-DKISSFFT_SOURCE_DIR=$kiss"
if($LASTEXITCODE -ne 0){exit $LASTEXITCODE}
& $Cmake --build $build --parallel 4
if($LASTEXITCODE -ne 0){exit $LASTEXITCODE}
$bins = Join-Path $ndk 'toolchains\llvm\prebuilt\windows-x86_64\bin'
$target = @{ 'armeabi-v7a'='armv7a-linux-androideabi29';'arm64-v8a'='aarch64-linux-android29';'x86'='i686-linux-android29';'x86_64'='x86_64-linux-android29' }[$Abi]
$archive = (Get-ChildItem -Path $build -Recurse -File -Filter libchromaprint.a | Select-Object -First 1).FullName
if (!$archive) { throw 'Chromaprint archive not built' }
& "$bins\$target-clang++.cmd" -std=c++17 -O2 -shared -static-libstdc++ "-I$src\src" "$PSScriptRoot\radio_fingerprint_jni.cpp" $archive -lm -o "$out\libspotv_radio_fingerprint.so"
if($LASTEXITCODE -ne 0){exit $LASTEXITCODE}
Get-FileHash -Algorithm SHA256 -LiteralPath "$out\libspotv_radio_fingerprint.so"
