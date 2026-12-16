# Run after building frontend and running ArchiveIntegrationTest. Never starts MySQL.
[CmdletBinding()]
param([string]$JavaHome = $env:JAVA_HOME, [switch]$R01)
$ErrorActionPreference = 'Stop'
$backend = (Resolve-Path (Join-Path $PSScriptRoot '../backend')).Path
$java = if ($JavaHome) { Join-Path $JavaHome 'bin/java.exe' } else { (Get-Command java.exe).Source }
$report = Join-Path $backend 'target/surefire-reports/TEST-com.example.equipment.archive.ArchiveIntegrationTest.xml'
$dist = Join-Path $backend '../frontend/dist/index.html'
$port = 18161
$suffix = ''
$flag = ''
if ($R01) {
    $dist = Join-Path $backend '../output/r01-ui/index.html'
    $port = 18162
    $suffix = '-r01'
    $flag = ' --r01'
}
if ([Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners().Port -contains $port) {
    throw "Port $port is already in use. No service was stopped."
}
if (!(Test-Path -LiteralPath $dist)) { throw 'Run npm run build in frontend first.' }
if (!(Test-Path -LiteralPath $report)) { throw 'Run mvn test in backend first.' }
$suite = ([xml](Get-Content -LiteralPath $report -Raw -Encoding UTF8)).testsuite
if ($suite.failures -ne '0' -or $suite.errors -ne '0') { throw 'ArchiveIntegrationTest must pass.' }
$classpath = ($suite.properties.property | Where-Object name -eq 'java.class.path').value
if (!$classpath -or !$classpath.Contains('test-classes')) { throw 'Invalid Surefire test classpath.' }
$argsPath = Join-Path $backend "target/archive-preview$suffix.args"
[IO.File]::WriteAllText($argsPath, '-cp "' + $classpath.Replace('\','/') + '" preview.ArchivePreview' + $flag)
$process = Start-Process -FilePath $java -ArgumentList "@target/archive-preview$suffix.args" -PassThru -WindowStyle Hidden `
  -WorkingDirectory $backend -RedirectStandardOutput (Join-Path $backend "target/archive-server$suffix.log") `
  -RedirectStandardError (Join-Path $backend "target/archive-server$suffix-errors.log")
for ($i = 0; $i -lt 45; $i++) {
    Start-Sleep -Seconds 1
    if ($process.HasExited) { throw 'Preview exited. See backend/target/archive-server*.log.' }
    try {
        $data = Invoke-RestMethod -Uri "http://127.0.0.1:$port/api/archives" -TimeoutSec 2
        if ($data.items[0].source -eq 'P1_DEMO') {
            Write-Output "Archive preview PID $($process.Id) http://127.0.0.1:$port/#equipment-archives"
            return
        }
    } catch { continue }
}
throw 'Preview did not start in time. See backend/target/archive-server*.log.'
