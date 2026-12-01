# Собирает HryuPult.exe системным компилятором C# (.NET Framework 4.x),
# который уже есть в Windows. Ничего устанавливать не нужно.
#
#   powershell -ExecutionPolicy Bypass -File pult\build.ps1

$ErrorActionPreference = "Stop"

$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$csc = Join-Path $env:WINDIR "Microsoft.NET\Framework64\v4.0.30319\csc.exe"
if (-not (Test-Path $csc)) {
    $csc = Join-Path $env:WINDIR "Microsoft.NET\Framework\v4.0.30319\csc.exe"
}
if (-not (Test-Path $csc)) {
    throw "Не найден csc.exe: нужен .NET Framework 4.x"
}

$out = Join-Path $here "HryuPult.exe"
& $csc /nologo /target:winexe /optimize+ "/out:$out" `
    /r:System.dll /r:System.Core.dll /r:System.Drawing.dll `
    /r:System.Windows.Forms.dll /r:System.Web.Extensions.dll `
    (Join-Path $here "HryuPult.cs")

if ($LASTEXITCODE -ne 0) { throw "Сборка не удалась" }

Get-Item $out | ForEach-Object {
    "{0}: {1:N0} КБ" -f $_.Name, ($_.Length / 1KB)
}