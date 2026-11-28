# Puts the public sample set for S1-T1 into ./resources (see docs/ingestion.md, "Sample set").
# Downloads what can be downloaded by script and prints what has to be saved from a browser.
# The PDFs are not committed (see .gitignore).
$ErrorActionPreference = 'Stop'
$root = Join-Path $PSScriptRoot '..\resources'

$downloads = @(
    @{ Url = 'https://www.enqa.eu/wp-content/uploads/2015/11/ESG_2015.pdf'
       Target = '_shared\accreditation_standard\esg-2015.pdf' }
)

# EUR-Lex answers scripted requests with a bot challenge (HTTP 202, empty body): save these from a browser.
$manual = @(
    @{ Url = 'https://eur-lex.europa.eu/legal-content/RO/TXT/PDF/?uri=CELEX:32016R0679'
       Target = '_shared\external_regulation\gdpr-ro.pdf' },
    @{ Url = 'https://eur-lex.europa.eu/legal-content/EN/TXT/PDF/?uri=OJ:L_202401689'
       Target = '_shared\external_regulation\ai-act-en.pdf' }
)

foreach ($d in $downloads) {
    $path = Join-Path $root $d.Target
    if (Test-Path $path) { Write-Host "exists   $($d.Target)"; continue }
    New-Item -ItemType Directory -Force (Split-Path $path) | Out-Null
    Invoke-WebRequest -Uri $d.Url -OutFile $path -TimeoutSec 60
    $header = [System.Text.Encoding]::ASCII.GetString([System.IO.File]::ReadAllBytes($path)[0..4])
    if ($header -ne '%PDF-') { Remove-Item $path; throw "Not a PDF: $($d.Url)" }
    Write-Host "fetched  $($d.Target)"
    Start-Sleep -Seconds 3   # be polite to the source
}

foreach ($m in $manual) {
    $path = Join-Path $root $m.Target
    if (Test-Path $path) { Write-Host "exists   $($m.Target)"; continue }
    New-Item -ItemType Directory -Force (Split-Path $path) | Out-Null
    Write-Host "MANUAL   open $($m.Url)"
    Write-Host "         and save it as $path"
}
Write-Host "Add tenant documents under resources\<tenant>\internal_policy\ and resources\<tenant>\audit_report\."
