$ErrorActionPreference='Stop'
Push-Location (Split-Path $PSScriptRoot -Parent)
try {
  $dir=Join-Path $PWD 'build\phone-test'
  New-Item -ItemType Directory -Force -Path $dir | Out-Null
  $csc=Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
  $ref='windows\deps\Microsoft.Web.WebView2'
  & $csc /nologo /utf8output /codepage:65001 /platform:x64 /out:$dir\Host.exe /main:Shizhen.PhoneHost /r:System.Web.Extensions.dll /r:$ref.Core.dll /r:$ref.WinForms.dll windows\Program.cs windows\Originals.cs windows\Catalog.cs windows\Sync.cs windows\Restore.cs windows\Delivery.cs windows\Inbox.cs windows\Backup.cs windows\Receipts.cs windows\Resident.cs /r:System.Security.dll tests\iphone\Host.cs
  if($LASTEXITCODE){throw "Host compilation failed"}
  dotnet build tests/iphone/Client.csproj --nologo -o $dir
  if($LASTEXITCODE){throw "Client compilation failed"}
  & "$dir\Host.exe" "$dir\Client.dll"
  if($LASTEXITCODE){throw "iPhone transport test failed"}
} finally { Pop-Location }
