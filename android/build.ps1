param([string]$Jdk=$env:JAVA_HOME,[string]$Sdk=$env:ANDROID_HOME,[string]$Tools,[string]$Platform,[string]$Key,[switch]$Release,[string]$KeyAlias)
$ErrorActionPreference='Stop'
Push-Location $PSScriptRoot
try {
 if(!$Tools){$Tools=Join-Path $Sdk 'build-tools\35.0.0'}
 if(!$Platform){$Platform=Join-Path $Sdk 'platforms\android-35\android.jar'}
 $Jdk=(Resolve-Path -LiteralPath $Jdk).Path
 $java=Join-Path $Jdk 'bin\java.exe'
 if($Release -and (!$Key -or !(Test-Path -LiteralPath $Key) -or !$KeyAlias -or $KeyAlias -eq 'shizhen-test' -or !$env:SHIZHEN_STORE_PASS -or !$env:SHIZHEN_KEY_PASS)){throw 'Release requires a production key, alias and signing environment variables.'}
 if(!$Key){$Key=Join-Path $env:USERPROFILE '.android\shizhen-test.keystore'}
 function Assert-MobileBuild([string]$stage){if($LASTEXITCODE -ne 0){throw "$stage failed"}}
 $tmp=Join-Path $PSScriptRoot ('build\'+[guid]::NewGuid().ToString('N'))
 New-Item -ItemType Directory "$tmp\classes","$tmp\dex" -Force|Out-Null
 $core=(Resolve-Path 'lib\zxing-core-3.5.3.jar').Path
 & "$Tools\aapt2.exe" compile --dir res -o "$tmp\res.zip"
 Assert-MobileBuild 'resources'
 & "$Tools\aapt2.exe" link -I $Platform -A assets --manifest AndroidManifest.xml -o "$tmp\base.apk" "$tmp\res.zip"
 Assert-MobileBuild 'manifest'
 & "$Jdk\bin\javac.exe" -encoding UTF-8 -source 8 -target 8 -Xlint:-options -classpath "$Platform;$core" -d "$tmp\classes" src\Link.java src\Review.java src\SendPhotos.java src\BackupPolicy.java src\BackupJob.java src\Ledger.java src\HomeSetup.java src\Gallery.java src\GalleryStore.java src\GalleryImages.java src\Journey.java src\RestoreCenter.java src\RestoreFiles.java src\RestoreSearch.java
 Assert-MobileBuild 'javac'
 & "$Jdk\bin\jar.exe" cf "$tmp\app.jar" -C "$tmp\classes" .
 Assert-MobileBuild 'jar'
 & $java -cp "$Tools\lib\d8.jar" com.android.tools.r8.D8 --min-api 26 --lib $Platform --output "$tmp\dex" "$tmp\app.jar" $core
 Assert-MobileBuild 'dex'
 & "$Jdk\bin\jar.exe" uMf "$tmp\base.apk" -C "$tmp\dex" classes.dex
 Assert-MobileBuild 'pack'
 & "$Tools\zipalign.exe" -f 4 "$tmp\base.apk" "$tmp\aligned.apk"
 Assert-MobileBuild 'align'
 if(!(Test-Path -LiteralPath $Key)){
  New-Item -Type Directory -Force -Path (Split-Path -Parent $Key)|Out-Null
  & "$Jdk\bin\keytool.exe" -genkeypair -noprompt -keystore $Key -alias shizhen-test -keyalg RSA -keysize 3072 -validity 3650 -storepass android -keypass android -dname "CN=Shizhen Local Test"
  Assert-MobileBuild 'test key'
 }
 $out=Join-Path $PSScriptRoot 'build\Shizhen-v0.9.6-r18-Android.apk'
 if($Release){
  $out=Join-Path $PSScriptRoot 'build\Shizhen-v0.9.6-r18-Android-release.apk'
  & $java -jar "$Tools\lib\apksigner.jar" sign --ks $Key --ks-key-alias $KeyAlias --ks-pass env:SHIZHEN_STORE_PASS --key-pass env:SHIZHEN_KEY_PASS --out $out "$tmp\aligned.apk"
 }else{
  & $java -jar "$Tools\lib\apksigner.jar" sign --ks $Key --ks-key-alias shizhen-test --ks-pass pass:android --out $out "$tmp\aligned.apk"
 }
 Assert-MobileBuild 'sign'
 & $java -jar "$Tools\lib\apksigner.jar" verify --verbose $out
 Assert-MobileBuild 'verify'
 Get-Item $out
}finally{Pop-Location}
