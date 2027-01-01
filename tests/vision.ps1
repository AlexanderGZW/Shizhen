# Optional Windows integration check. Run from a desktop session with WebView2.
$ErrorActionPreference='Stop'
Push-Location (Split-Path $PSScriptRoot -Parent)
try {
  $dir=Join-Path $PWD ('build\vision-'+[guid]::NewGuid().ToString('N'))
  New-Item -ItemType Directory -Path $dir | Out-Null
  Copy-Item windows\deps\*WebView2*.dll -Destination $dir
  $ref=Join-Path $dir 'Microsoft.Web.WebView2'
  $csc=Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
  & $csc /nologo /utf8output /codepage:65001 /platform:x64 /out:$dir\VisionTest.exe /r:System.Web.Extensions.dll /r:$ref.Core.dll /r:$ref.WinForms.dll tests\VisionTest.cs tests\ReviewBridge.cs
  if($LASTEXITCODE -ne 0){throw 'Vision test compile failed'}
  & "$dir\VisionTest.exe"
  if($LASTEXITCODE -ne 0){throw 'Vision test failed'}
}finally{Pop-Location}
