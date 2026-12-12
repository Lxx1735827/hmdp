param(
    [int]$Users = 100,
    [int]$RampUp = 1,
    [int]$Loops = 1,
    [string]$VoucherId = "202612120000000004",
    [string]$Jmeter = "D:\codex\tools\apache-jmeter-5.6.3\bin\jmeter.bat"
)

$ErrorActionPreference = "Stop"

$perfData = Split-Path -Parent $MyInvocation.MyCommand.Path
$projectRoot = Split-Path -Parent $perfData
$stamp = Get-Date -Format "yyyyMMdd-HHmmss"
$resultFile = Join-Path $perfData "jmeter-$stamp.jtl"
$reportDir = Join-Path $perfData "jmeter-report-$stamp"
$testPlan = Join-Path $perfData "hmdp-seckill.jmx"
$csvFile = Join-Path $perfData "users.csv"

if (-not (Test-Path -LiteralPath $csvFile)) {
    throw "CSV file not found: $csvFile"
}

Push-Location $projectRoot
try {
    Write-Host "Users=$Users RampUp=${RampUp}s Loops=$Loops VoucherId=$VoucherId"
    & $Jmeter `
        -n `
        -t $testPlan `
        -l $resultFile `
        -e `
        -o $reportDir `
        "-Jusers=$Users" `
        "-Jrampup=$RampUp" `
        "-Jloops=$Loops" `
        "-JvoucherId=$VoucherId" `
        "-JcsvFile=$csvFile" `
        "-Jjmeter.save.saveservice.response_data=true" `
        "-Jsample_variables=userId,phone,perfIp"

    if ($LASTEXITCODE -ne 0) {
        throw "JMeter exited with code $LASTEXITCODE"
    }
}
finally {
    Pop-Location
}

Write-Host "Result file: $resultFile"
Write-Host "HTML report: $(Join-Path $reportDir 'index.html')"
