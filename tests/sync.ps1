param([string]$Jdk=$env:JAVA_HOME)
$ErrorActionPreference='Stop'
Push-Location (Split-Path $PSScriptRoot -Parent)
try{
 $csc=Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
 $dir=Join-Path $PWD 'build\sync-test'
 New-Item -ItemType Directory -Force -Path $dir|Out-Null
 # Only the loopback test copy may answer discovery on 127.0.0.1.
 $local=[IO.File]::ReadAllText("$PWD\windows\Resident.cs").Replace('IPAddress.IsLoopback(host)||home==null','!IPAddress.IsLoopback(host)||home==null').Replace('new UdpClient(home.record.port)','new UdpClient(new IPEndPoint(host,home.record.port))')
 [IO.File]::WriteAllText("$dir\LocalResident.cs",$local)
 $ref='windows\deps\Microsoft.Web.WebView2'
 & $csc /nologo /utf8output /codepage:65001 /platform:x64 /out:$dir\SyncTest.exe /main:Shizhen.SyncTest /r:System.Web.Extensions.dll /r:$ref.Core.dll /r:$ref.WinForms.dll windows\Program.cs windows\Originals.cs windows\ContainerIntegrity.cs windows\Catalog.cs windows\Sync.cs windows\Restore.cs windows\Delivery.cs windows\Inbox.cs windows\Backup.cs windows\Receipts.cs "$dir\LocalResident.cs" /r:System.Security.dll tests\SyncTest.cs
 if($LASTEXITCODE -ne 0){throw 'Test compile failed'}
 # Permit loopback only in the test copy, so the test never opens a LAN port.
 $java=[IO.File]::ReadAllText("$PWD\android\src\Link.java").Replace('!ip.isSiteLocalAddress()','!ip.isLoopbackAddress()')
 [IO.File]::WriteAllText("$dir\Link.java",$java)
 & "$Jdk\bin\javac.exe" -encoding UTF-8 -d $dir "$dir\Link.java" tests\LinkTest.java android\src\RestoreSearch.java tests\RestoreSearchTest.java android\src\BackupPolicy.java tests\BackupPolicyTest.java
 if($LASTEXITCODE -ne 0){throw 'Java test compile failed'}
 & "$Jdk\bin\java.exe" -cp $dir app.shizhen.lan.RestoreSearchTest
 if($LASTEXITCODE -ne 0){throw 'Filter tests failed'}
 & "$Jdk\bin\java.exe" -cp $dir app.shizhen.lan.BackupPolicyTest
 if($LASTEXITCODE -ne 0){throw 'Backup policy tests failed'}
 & "$dir\SyncTest.exe" "$Jdk\bin\java.exe" $dir
 if($LASTEXITCODE -ne 0){throw 'Transport tests failed'}
}finally{Pop-Location}
