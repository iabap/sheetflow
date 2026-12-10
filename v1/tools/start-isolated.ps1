param([switch]$TestUI)
$ErrorActionPreference='Stop'
# Prefer explicit runtime paths. On this workstation, reuse installed binaries only, never existing data.
if (!$env:XZF_ISOLATED_MYSQLD) {
  $bin=Get-Command mysqld.exe -ErrorAction SilentlyContinue | Select-Object -First 1
  if ($bin) {$env:XZF_ISOLATED_MYSQLD=$bin.Source} else {$env:XZF_ISOLATED_MYSQLD=(Get-Process mysqld -ErrorAction SilentlyContinue | Select-Object -First 1).Path}
}
if (!$env:XZF_ISOLATED_MYSQLD) {throw 'Set XZF_ISOLATED_MYSQLD to the MySQL 8 mysqld executable.'}
if (!$env:JAVA_HOME -and !(Get-Command java.exe -ErrorAction SilentlyContinue)) {
  $sibling=Join-Path $env:XZF_ISOLATED_MYSQLD '..\..\..\..\build-tools\jdk17.0.21_1';if(Test-Path -LiteralPath (Join-Path $sibling 'bin\java.exe')){$env:JAVA_HOME=[IO.Path]::GetFullPath($sibling)}else{throw 'Set JAVA_HOME to a Java 17 installation.'}
}
$entry=Join-Path $PSScriptRoot 'isolated.mjs'
if($TestUI){node $entry --test}else{node $entry}
exit $LASTEXITCODE
