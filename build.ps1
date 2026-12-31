$ErrorActionPreference='Stop'
Set-Location -LiteralPath $PSScriptRoot
Add-Type -AssemblyName System.IO.Compression.FileSystem
$compiler=Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
$ref='windows\deps\Microsoft.Web.WebView2'
$dir='build\'+[guid]::NewGuid().ToString('N')
$stage=Join-Path $dir 'app'
New-Item -ItemType Directory -Force -Path $stage | Out-Null
Copy-Item windows\deps\*.dll $stage
Copy-Item -LiteralPath 'web' -Destination $stage -Recurse
$fx=Split-Path -Parent $compiler
$sdk=dotnet --list-sdks | Select-Object -Last 1
if($sdk -notmatch '^([^ ]+) \[(.+)\]'){throw 'The .NET SDK is required for the decoder build.'}
$roslyn=Join-Path $Matches[2] ($Matches[1]+'\Roslyn\bincore\csc.dll')
dotnet $roslyn /nologo /utf8output /codepage:65001 /nostdlib /optimize+ /target:exe /platform:x64 /out:$stage\Decoder.exe /r:$fx\mscorlib.dll /r:$fx\System.dll /r:$fx\System.Core.dll /r:$fx\System.Web.Extensions.dll /r:$fx\netstandard.dll /r:$stage\Magick.NET-Q8-x64.dll /r:$stage\Magick.NET.Core.dll windows\Decoder.cs windows\ContainerIntegrity.cs
if($LASTEXITCODE -ne 0){throw 'Decoder build failed'}
& $compiler /nologo /utf8output /codepage:65001 /target:winexe /optimize+ /platform:x64 /win32icon:windows\app.ico /out:$stage\Shizhen.exe /r:System.Web.Extensions.dll /r:$ref.Core.dll /r:$ref.WinForms.dll windows\Program.cs windows\Originals.cs windows\ContainerIntegrity.cs windows\Catalog.cs windows\Sync.cs windows\Restore.cs windows\Delivery.cs windows\Inbox.cs windows\Backup.cs windows\Receipts.cs windows\Resident.cs /r:System.Security.dll
if($LASTEXITCODE -ne 0){throw 'Application build failed'}
$pack=Join-Path (Resolve-Path $dir).Path 'assets.zip'
[System.IO.Compression.ZipFile]::CreateFromDirectory((Resolve-Path $stage).Path,$pack)
& $compiler /nologo /utf8output /codepage:65001 /target:winexe /optimize+ /platform:x64 /win32icon:windows\app.ico /out:build\Shizhen-Windows-x64.exe /r:System.IO.Compression.dll /r:System.IO.Compression.FileSystem.dll "/resource:$pack,assets.zip" windows\Launcher.cs
if($LASTEXITCODE -ne 0){throw 'Launcher build failed'}
Get-Item -LiteralPath 'build\Shizhen-Windows-x64.exe'

