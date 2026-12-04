# Finds out which Amazon Bedrock models the AWS keys in .env can actually call.
#
#   powershell -ExecutionPolicy Bypass -File scripts\bedrock-model-check.ps1
#   powershell -ExecutionPolicy Bypass -File scripts\bedrock-model-check.ps1 -Regions us-east-1
#
# Needs only the AWS CLI v2. The IAM user may only have bedrock:InvokeModel (no permission to
# list models), so instead of listing, this sends one tiny request to each candidate model:
# a two-word prompt for text models, "hello" for embedding models. Each successful call costs
# a fraction of a cent. For each model it tries the plain ID, then the regional and global
# inference-profile IDs, and reports the first one that is recognised.

param([string[]]$Regions = @('ap-southeast-1', 'us-east-1'))

$root = Split-Path -Parent $PSScriptRoot
$envFile = Join-Path $root '.env'
if (Test-Path $envFile) {
    Get-Content $envFile | ForEach-Object {
        if ($_ -match '^\s*(AWS_[A-Z_]+)\s*=\s*(.*?)\s*$') { Set-Item "env:$($Matches[1])" $Matches[2] }
    }
}
if (-not (Get-Command aws -ErrorAction SilentlyContinue)) {
    Write-Host 'The AWS CLI is not installed: winget install Amazon.AWSCLI'
    exit 1
}
$account = cmd /c "aws sts get-caller-identity --query Account --output text 2>&1"
if ($LASTEXITCODE -ne 0) {
    Write-Host "No usable AWS credentials: $account"
    exit 1
}
Write-Host "AWS account: $account"

# The temp folder is passed to the AWS CLI unquoted, so it must not contain spaces.
$tmp = Join-Path $env:SystemRoot "Temp\bedrock-model-check"
if ([IO.Path]::GetTempPath() -notmatch " ") { $tmp = Join-Path ([IO.Path]::GetTempPath()) "bedrock-model-check" }
New-Item -ItemType Directory -Force -Path $tmp | Out-Null
$msgFile = Join-Path $tmp 'msg.json'
$titanFile = Join-Path $tmp 'titan.json'
$cohereFile = Join-Path $tmp 'cohere.json'
$outFile = Join-Path $tmp 'out.json'
'[{"role":"user","content":[{"text":"Reply with one word: ok"}]}]' | Out-File -Encoding ascii $msgFile
'{"inputText":"hello"}' | Out-File -Encoding ascii $titanFile
'{"texts":["hello"],"input_type":"search_query"}' | Out-File -Encoding ascii $cohereFile

# Text models are called with the Converse API, which every Bedrock text model supports.
$textModels = @(
    'anthropic.claude-haiku-4-5-20251001-v1:0',
    'anthropic.claude-sonnet-4-5-20250929-v1:0',
    'anthropic.claude-3-haiku-20240307-v1:0',
    'amazon.nova-micro-v1:0',
    'amazon.nova-lite-v1:0',
    'amazon.nova-pro-v1:0',
    'amazon.nova-2-lite-v1:0',
    'amazon.titan-text-express-v1',
    'amazon.titan-text-lite-v1',
    'meta.llama3-1-8b-instruct-v1:0',
    'meta.llama3-1-70b-instruct-v1:0',
    'meta.llama3-2-3b-instruct-v1:0',
    'meta.llama3-3-70b-instruct-v1:0',
    'meta.llama4-scout-17b-instruct-v1:0',
    'mistral.mistral-7b-instruct-v0:2',
    'mistral.mixtral-8x7b-instruct-v0:1',
    'mistral.mistral-small-2402-v1:0',
    'mistral.mistral-large-2402-v1:0',
    'cohere.command-r-v1:0',
    'cohere.command-r-plus-v1:0',
    'ai21.jamba-1-5-mini-v1:0',
    'deepseek.r1-v1:0',
    'deepseek.v3-v1:0',
    'openai.gpt-oss-20b-1:0',
    'openai.gpt-oss-120b-1:0',
    'qwen.qwen3-32b-v1:0'
)
$embeddingModels = @(
    @{ id = 'amazon.titan-embed-text-v2:0'; body = $titanFile },
    @{ id = 'amazon.titan-embed-text-v1'; body = $titanFile },
    @{ id = 'cohere.embed-english-v3'; body = $cohereFile },
    @{ id = 'cohere.embed-multilingual-v3'; body = $cohereFile }
)

function Get-Prefix([string]$region) {
    if ($region.StartsWith('us-')) { return 'us.' }
    if ($region.StartsWith('eu-')) { return 'eu.' }
    if ($region.StartsWith('ap-')) { return 'apac.' }
    return ''
}

# Returns WORKS, BLOCKED, RETIRED, DENIED, NEXT (try another ID form) or OTHER: <message>.
function Get-Status([string]$output, [int]$exitCode) {
    if ($exitCode -eq 0) { return 'WORKS' }
    if ($output -match 'Operation not allowed') { return 'BLOCKED' }
    if ($output -match 'end of its life') { return 'RETIRED' }
    if ($output -match 'AccessDenied') { return 'DENIED' }
    if ($output -match 'identifier is invalid|on-demand throughput|inference profile|not supported|could not be resolved|ResourceNotFound') { return 'NEXT' }
    $short = ($output -replace '\s+', ' ').Trim()
    if ($short.Length -gt 140) { $short = $short.Substring(0, 140) + '...' }
    return "OTHER: $short"
}

function Test-Model([string]$region, [string]$baseId, [string]$bodyFile) {
    $candidates = @($baseId, ((Get-Prefix $region) + $baseId), ('global.' + $baseId)) | Select-Object -Unique
    $last = 'NOT FOUND'
    foreach ($id in $candidates) {
        if ($bodyFile) {
            $out = cmd /c "aws bedrock-runtime invoke-model --region $region --model-id $id --body fileb://$bodyFile $outFile 2>&1"
        } else {
            $out = cmd /c "aws bedrock-runtime converse --region $region --model-id $id --messages file://$msgFile --query output.message.content[0].text --output text 2>&1"
        }
        $status = Get-Status ($out -join ' ') $LASTEXITCODE
        if ($status -eq 'NEXT') { $last = 'NOT FOUND'; continue }
        return @{ status = $status; id = $id }
    }
    return @{ status = $last; id = $baseId }
}

$labels = @{
    'WORKS'     = 'WORKS      ';
    'BLOCKED'   = 'blocked    ';
    'RETIRED'   = 'retired    ';
    'DENIED'    = 'no access  ';
    'NOT FOUND' = 'not offered'
}
$working = @()
foreach ($region in $Regions) {
    Write-Host ""
    Write-Host "=== ${region}: embedding models"
    foreach ($m in $embeddingModels) {
        $r = Test-Model $region $m.id $m.body
        $label = if ($labels.ContainsKey($r.status)) { $labels[$r.status] } else { $r.status }
        Write-Host ("  {0}  {1}" -f $label, $r.id)
        if ($r.status -eq 'WORKS') { $working += "$region  embedding  $($r.id)" }
    }
    Write-Host "=== ${region}: text models"
    foreach ($id in $textModels) {
        $r = Test-Model $region $id $null
        $label = if ($labels.ContainsKey($r.status)) { $labels[$r.status] } else { $r.status }
        Write-Host ("  {0}  {1}" -f $label, $r.id)
        if ($r.status -eq 'WORKS') { $working += "$region  text       $($r.id)" }
    }
}

Write-Host ""
Write-Host "Models this account can call:"
if ($working.Count -eq 0) { Write-Host '  none' } else { $working | ForEach-Object { Write-Host "  $_" } }
Write-Host ""
Write-Host 'blocked = the account may not call it (e.g. the AWS Free plan); retired = end of life;'
Write-Host 'no access = IAM or model access not granted; not offered = not available in that region.'
Remove-Item -Recurse -Force $tmp -ErrorAction SilentlyContinue
