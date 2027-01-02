# Run only on a dedicated emulator. Install a separate, permission-free
# test application and remove only that package when finished.
param(
    [Parameter(Mandatory=$true)][ValidatePattern('^emulator-\d+$')][string]$Serial,
    [Parameter(Mandatory=$true)][string]$Jdk,
    [Parameter(Mandatory=$true)][string]$Tools,
    [Parameter(Mandatory=$true)][string]$Platform,
    [Parameter(Mandatory=$true)][string]$Adb
)
$ErrorActionPreference='Stop'
function Assert-GestureStep([string]$Step){
    if($LASTEXITCODE -ne 0){throw "Gesture test failed in $Step"}
}
$root=Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
$android=Join-Path $root android
$package='app.shizhen.gesturetest'
$installed=& $Adb -s $Serial shell pm list packages $package
Assert-GestureStep 'check emulator'
if($installed -match "package:$package"){throw 'Test app already installed. Use a clean test emulator.'}
$work=Join-Path $root ('build\gestures-'+[guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory "$work\classes","$work\dex"|Out-Null
$core=Join-Path $android 'lib\zxing-core-3.5.3.jar'
$java=Join-Path $Jdk bin\java.exe
$sources=(Get-ChildItem "$android\src\*.java").FullName
& "$Tools\aapt2.exe" link -I $Platform --manifest "$PSScriptRoot\AndroidManifest.xml" -o "$work\test.apk"
Assert-GestureStep 'manifest'
& "$Jdk\bin\javac.exe" -encoding UTF-8 -source 8 -target 8 -Xlint:-options -classpath "$Platform;$core" -d "$work\classes" @sources "$PSScriptRoot\GestureTest.java" "$PSScriptRoot\BackupQueueCheck.java" "$PSScriptRoot\DirectoryCheck.java" "$PSScriptRoot\ReviewCheck.java" "$PSScriptRoot\WantedCheck.java" "$PSScriptRoot\RestoreCheck.java" "$PSScriptRoot\JourneyCheck.java"
Assert-GestureStep 'javac'
& "$Jdk\bin\jar.exe" cf "$work\app.jar" -C "$work\classes" .
Assert-GestureStep 'classes'
& $java -cp "$Tools\lib\d8.jar" com.android.tools.r8.D8 --min-api 29 --lib $Platform --output "$work\dex" "$work\app.jar" $core
Assert-GestureStep 'dex'
& "$Jdk\bin\jar.exe" uMf "$work\test.apk" -C "$work\dex" classes.dex
Assert-GestureStep 'packaging'
& "$Tools\zipalign.exe" -f 4 "$work\test.apk" "$work\aligned.apk"
Assert-GestureStep 'zipalign'
& "$Jdk\bin\keytool.exe" -genkeypair -noprompt -keystore "$work\temporary.keystore" -alias test -keyalg RSA -keysize 2048 -validity 1 -storepass android -keypass android -dname "CN=Local Gesture Test"
Assert-GestureStep 'temporary test certificate'
& $java -jar "$Tools\lib\apksigner.jar" sign --ks "$work\temporary.keystore" --ks-pass pass:android "$work\aligned.apk"
Assert-GestureStep 'signing'
Remove-Item -LiteralPath "$work\temporary.keystore"
& $Adb -s $Serial install --no-incremental -t "$work\aligned.apk"
Assert-GestureStep 'test install'
try{
    $first=& $Adb -s $Serial shell am instrument -w -r -e directory prepare "$package/app.shizhen.lan.GestureTest"
    $first
    Assert-GestureStep 'directory setup'
    if(!($first -match 'PASS \| directory interrupted') -or !($first -match 'INSTRUMENTATION_CODE: -1')){throw 'Directory setup failed'}
    & $Adb -s $Serial shell am force-stop $package
    Assert-GestureStep 'restart isolated test process'
    $result=& $Adb -s $Serial shell am instrument -w -r "$package/app.shizhen.lan.GestureTest"
    $result
    Assert-GestureStep 'instrumentation'
    if(!($result -match 'PASS \| Android grid') -or !($result -match 'PASS \| Android review page') -or
        !($result -match 'PASS \| Android restore directory') -or !($result -match 'PASS \| Android travel pins') -or
        !($result -match 'PASS \| Android travel identity') -or
        !($result -match 'PASS \| Android idle backup sample') -or
        !($result -match 'PASS \| Android restore request pages') -or
        !($result -match 'INSTRUMENTATION_CODE: -1')){throw 'Android instrumentation assertions failed'}
}finally{
    & $Adb -s $Serial uninstall $package
}
