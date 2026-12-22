# Spustenie bez Dockera na Windows: powershell -ExecutionPolicy Bypass -File start.ps1
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
if (-not (Test-Path .venv)) { python -m venv .venv }
if ($LASTEXITCODE) { throw 'Chyba Python 3.12+: winget install Python.Python.3.13 --scope user' }
$py = '.venv\Scripts\python.exe'
& $py -m pip install -q --disable-pip-version-check -c constraints.txt -e backend -e mcp
if ($LASTEXITCODE) { throw 'Instalacia zavislosti zlyhala.' }
& $py -m firn
