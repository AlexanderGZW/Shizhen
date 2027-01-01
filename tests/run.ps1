$ErrorActionPreference='Stop'
Push-Location (Split-Path $PSScriptRoot -Parent)
try {
  node --check web/app.js
  if($LASTEXITCODE -ne 0){throw "UI syntax check failed"}
  node --check web/checkPanel.js
  if($LASTEXITCODE -ne 0){throw "Assessment UI syntax check failed"}
  node test.mjs
  if($LASTEXITCODE -ne 0){throw "JS tests failed"}
  $csc=Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
  $ref='windows\deps\Microsoft.Web.WebView2'
  New-Item -Type Directory -Force build | Out-Null
  & $csc /nologo /utf8output /codepage:65001 /platform:x64 /out:build\CatalogTest.exe /main:Shizhen.CatalogTest /r:System.Web.Extensions.dll /r:$ref.Core.dll /r:$ref.WinForms.dll windows\Program.cs windows\Originals.cs windows\ContainerIntegrity.cs windows\Catalog.cs windows\Sync.cs windows\Restore.cs windows\Delivery.cs windows\Inbox.cs windows\Backup.cs windows\Receipts.cs windows\Resident.cs /r:System.Security.dll tests\CatalogTest.cs tests\RestoreBench.cs
  if($LASTEXITCODE -ne 0){throw "Test compile failed"}
  & .\build\CatalogTest.exe
  if($LASTEXITCODE -ne 0){throw "SQLite tests failed"}
}finally{Pop-Location}
