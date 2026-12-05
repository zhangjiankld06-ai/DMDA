# Windows built-in OCR (Windows.Media.Ocr) - no extra install, supports Chinese
# Usage: powershell -ExecutionPolicy Bypass -File ocr_win.ps1 -Path "img.png" -Out "result.txt"
# Writes recognized lines (one per line, UTF-8) to -Out file.
param(
    [Parameter(Mandatory=$true)][string]$Path,
    [Parameter(Mandatory=$false)][string]$Out = ""
)

Add-Type -AssemblyName System.Runtime.WindowsRuntime

$asTaskGeneric = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
    $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and
    $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1'
})[0]

function Await($WinRtTask, $ResultType) {
    $asTask = $asTaskGeneric.MakeGenericMethod($ResultType)
    $netTask = $asTask.Invoke($null, @($WinRtTask))
    $netTask.Wait(-1) | Out-Null
    $netTask.Result
}

[Windows.Storage.StorageFile, Windows.Storage, ContentType = WindowsRuntime] | Out-Null
[Windows.Graphics.Imaging.BitmapDecoder, Windows.Graphics.Imaging, ContentType = WindowsRuntime] | Out-Null
[Windows.Media.Ocr.OcrEngine, Windows.Media.Ocr, ContentType = WindowsRuntime] | Out-Null
[Windows.Globalization.Language, Windows.Globalization, ContentType = WindowsRuntime] | Out-Null

$file = Await ([Windows.Storage.StorageFile]::GetFileFromPathAsync($Path)) ([Windows.Storage.StorageFile])
$stream = Await ($file.OpenAsync([Windows.Storage.FileAccessMode]::Read)) ([Windows.Storage.Streams.IRandomAccessStream])
$decoder = Await ([Windows.Graphics.Imaging.BitmapDecoder]::CreateAsync($stream)) ([Windows.Graphics.Imaging.BitmapDecoder])
$bitmap = Await ($decoder.GetSoftwareBitmapAsync()) ([Windows.Graphics.Imaging.SoftwareBitmap])

$engine = $null
try {
    $lang = New-Object Windows.Globalization.Language("zh-Hans-CN")
    $engine = [Windows.Media.Ocr.OcrEngine]::TryCreateFromLanguage($lang)
} catch { $engine = $null }
if ($null -eq $engine) {
    try { $engine = [Windows.Media.Ocr.OcrEngine]::TryCreateFromUserProfileLanguages() } catch { $engine = $null }
}
if ($null -eq $engine) {
    if ($Out -ne "") { Set-Content -Path $Out -Value "ERROR:NO_OCR_ENGINE" -Encoding UTF8 }
    Write-Output "ERROR:NO_OCR_ENGINE"
    exit 1
}

$result = Await ($engine.RecognizeAsync($bitmap)) ([Windows.Media.Ocr.OcrResult])

# Post-process: remove spaces between CJK chars, normalize full-width punctuation
function Normalize([string]$s) {
    if ([string]::IsNullOrWhiteSpace($s)) { return "" }
    $s = $s -replace '[\uFF0E\u3002\uFF61]', '.'
    $s = $s -replace '[\uFF1A]', ':'
    $s = $s -replace '[\uFF0D\u2014\u2013\u2500]', '-'
    $s = $s -replace '[\uFF08]', '('
    $s = $s -replace '[\uFF09]', ')'
    $s = $s -replace '[\uFF0C]', ','
    $s = $s -replace '(?<=[\u4E00-\u9FFF\u3000-\u303F\uFF00-\uFFEF])\s+(?=[\u4E00-\u9FFF\u3000-\u303F\uFF00-\uFFEF])', ''
    $s = $s -replace '(?<=[\u4E00-\u9FFF])\s+(?=[:.,\uFF0C\u3001;\uFF1B])', ''
    return $s.Trim()
}

$lines = @()
foreach ($line in $result.Lines) { $lines += (Normalize $line.Text) }

if ($Out -ne "") {
    $lines | Set-Content -Path $Out -Encoding UTF8
} else {
    $lines | ForEach-Object { Write-Output $_ }
}
