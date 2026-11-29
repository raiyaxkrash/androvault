$ErrorActionPreference = "Stop"
$proj = "c:\Projects\androvault"
$tc = "c:\Projects\android-toolchain"
$jdk = Join-Path $tc "jdk"
$sdk = Join-Path $tc "sdk"
$bt  = Join-Path $sdk "build-tools\34.0.0"
$androidJar = Join-Path $sdk "platforms\android-34\android.jar"

$env:JAVA_HOME = $jdk
$env:PATH = "$jdk\bin;$bt;$env:PATH"

$build = Join-Path $proj "build"
$genSrc = Join-Path $build "gen"
$classes = Join-Path $build "classes"
$dexOut = Join-Path $build "dex"

if (Test-Path $build) { Remove-Item -Recurse -Force $build }
New-Item -ItemType Directory -Force -Path $genSrc, $classes, $dexOut | Out-Null

Write-Output ">>> 1. Compiling Android resources with aapt2..."
& "$bt\aapt2.exe" compile --dir (Join-Path $proj "res") -o (Join-Path $build "res.zip")
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }

Write-Output ">>> 2. Linking resources & generating R.java..."
$unalignedApk = Join-Path $build "unaligned.apk"
& "$bt\aapt2.exe" link `
  -o $unalignedApk `
  -I $androidJar `
  --manifest (Join-Path $proj "AndroidManifest.xml") `
  -A (Join-Path $proj "assets") `
  --java $genSrc `
  --min-sdk-version 29 `
  --target-sdk-version 34 `
  (Join-Path $build "res.zip")
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

Write-Output ">>> 3. Compiling Java sources..."
$javaFiles = @(Get-ChildItem -Recurse -Path (Join-Path $proj "src"), $genSrc -Filter "*.java" | ForEach-Object { $_.FullName })
& "$jdk\bin\javac.exe" --release 11 -encoding UTF-8 -classpath $androidJar -d $classes $javaFiles
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

Write-Output ">>> 4. Converting bytecode to DEX with d8..."
$classFiles = @(Get-ChildItem -Recurse -Path $classes -Filter "*.class" | ForEach-Object { $_.FullName })
& "$bt\d8.bat" --min-api 29 --lib $androidJar --output $dexOut $classFiles
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

Write-Output ">>> 5. Packing classes.dex..."
$7z = "C:\Program Files\7-Zip\7z.exe"
Push-Location $dexOut
& $7z a -tzip -mx=0 $unalignedApk classes.dex | Select-Object -Last 3
Pop-Location
if ($LASTEXITCODE -ne 0) { throw "7z dex pack failed" }

Write-Output ">>> 6. Aligning & signing APK..."
$alignedApk = Join-Path $build "aligned.apk"
& "$bt\zipalign.exe" -f -p 4 $unalignedApk $alignedApk
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

$ks = Join-Path $proj "androvault.keystore"
if (-not (Test-Path $ks)) {
  & "$jdk\bin\keytool.exe" -genkeypair -v `
    -keystore $ks -storepass "androvault2026" -keypass "androvault2026" `
    -alias "androvault" -keyalg RSA -keysize 2048 -validity 10000 `
    -dname "CN=AndroVault, OU=Personal, O=DigmaEdge, C=RU"
  if ($LASTEXITCODE -ne 0) { throw "keytool failed" }
}

$finalApk = Join-Path $proj "AndroVault-v1.0.0.apk"
& "$bt\apksigner.bat" sign `
  --v2-signing-enabled true --v3-signing-enabled true `
  --ks $ks --ks-key-alias "androvault" `
  --ks-pass "pass:androvault2026" --key-pass "pass:androvault2026" `
  --out $finalApk $alignedApk
if ($LASTEXITCODE -ne 0) { throw "apksigner sign failed" }

& "$bt\apksigner.bat" verify --verbose $finalApk | Select-Object -First 4
$sizeKb = [math]::Round((Get-Item $finalApk).Length / 1KB, 1)
Write-Output "BUILD_SUCCESS: $finalApk ($sizeKb KB)"
