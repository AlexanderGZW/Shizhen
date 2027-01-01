param(
  [string]$Jdk=$env:JAVA_HOME,
  [string]$Platform,
  [string]$Decoder,
  [string]$Fixtures,
  [string]$MoreRaw,
  [switch]$Vision
)
$ErrorActionPreference='Stop'
function Invoke-PhotoRegression {
  param([string[]]$Arguments)
  & python @Arguments
  if($LASTEXITCODE -ne 0){throw "Regression failed in $($Arguments[0])"}
}
if(-not $Jdk){throw 'Set JAVA_HOME or pass -Jdk'}
if([bool]$Decoder -ne [bool]$Fixtures -or ($MoreRaw -and !$Decoder)){
  throw 'Provide both -Decoder and -Fixtures for the native regressions'
}
# Resolve input paths from the caller's directory before changing location.
$Jdk=(Resolve-Path -LiteralPath $Jdk).Path
if($Platform){$Platform=(Resolve-Path -LiteralPath $Platform).Path}
if($Decoder){$Decoder=(Resolve-Path -LiteralPath $Decoder).Path}
if($Fixtures){$Fixtures=(Resolve-Path -LiteralPath $Fixtures).Path}
if($MoreRaw){$MoreRaw=(Resolve-Path -LiteralPath $MoreRaw).Path}
Push-Location (Split-Path $PSScriptRoot -Parent)
try {
  & ./tests/run.ps1
  if($Vision){& ./tests/vision.ps1}
  & ./tests/sync.ps1 -Jdk $Jdk
  $gallery=@('tests/gallery.py')
  if($Platform){$gallery+=@('--jdk',$Jdk,'--platform',$Platform)}
  else{Write-Warning 'No -Platform specified. Skipping Android SDK compile and gallery JVM tests.'}
  Invoke-PhotoRegression $gallery
  foreach($part in 'journey','restore','ledger'){
    Invoke-PhotoRegression @("tests/$part.py")
  }
  if($Decoder){
    $images=@('tests/decoder.py',$Decoder,$Fixtures)
    if($MoreRaw){$images+=$MoreRaw}
    Invoke-PhotoRegression $images
  }else{
    Write-Warning 'Skipping native RAW and HEIC fixtures. Running the bundled JPEG tests.'
    Invoke-PhotoRegression @('tests/decoder.py','--jpeg-only')
  }
}finally{Pop-Location}
