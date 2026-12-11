param([string]$Before = '510f641')

$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../..')).Path
Push-Location -LiteralPath $repo
try {
    $beforeSha = git rev-parse --verify "$Before^{commit}"
    if ($LASTEXITCODE -ne 0) { throw "Invalid baseline commit: $Before" }
    $afterSha = git rev-parse --verify HEAD
    if ($LASTEXITCODE -ne 0) { throw 'Cannot resolve HEAD' }
    $dirty = [bool](git status --porcelain)
    if ($LASTEXITCODE -ne 0) { throw 'Cannot read working tree status' }

    $scratch = Join-Path $repo ('.local/phase2-build-' + [guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory -Path $scratch | Out-Null
    try {
        $zip = Join-Path $scratch 'before.zip'
        $baseline = Join-Path $scratch 'source'
        git archive --format=zip --output=$zip $beforeSha
        if ($LASTEXITCODE -ne 0) { throw 'Cannot export baseline source' }
        Expand-Archive -LiteralPath $zip -DestinationPath $baseline

        Push-Location -LiteralPath $baseline
        try {
            .\mvnw.cmd -B -DskipTests package
            if ($LASTEXITCODE -ne 0) { throw 'Baseline jar build failed' }
        } finally {
            Pop-Location
        }
        .\mvnw.cmd -B -DskipTests package
        if ($LASTEXITCODE -ne 0) { throw 'After jar build failed' }

        $dataset = Join-Path $repo 'kaggle/dataset/phase2'
        New-Item -ItemType Directory -Force -Path $dataset | Out-Null
        Copy-Item -LiteralPath (Join-Path $baseline 'target/application.jar') -Destination (Join-Path $dataset 'application-before.jar')
        Copy-Item -LiteralPath (Join-Path $repo 'target/application.jar') -Destination (Join-Path $dataset 'application-after.jar')
        Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'phase2_benchmark.py'), (Join-Path $PSScriptRoot 'phase2_load.js') -Destination $dataset
        @{ before = $beforeSha; after_head = $afterSha; after_has_local_changes = $dirty } |
            ConvertTo-Json | Set-Content -Encoding UTF8 -LiteralPath (Join-Path $dataset 'revisions.json')
        Write-Output "Kaggle dataset: $dataset"
    } finally {
        $resolvedScratch = (Resolve-Path -LiteralPath $scratch).Path
        $local = (Resolve-Path -LiteralPath (Join-Path $repo '.local')).Path
        if ((Split-Path -Parent $resolvedScratch) -eq $local -and
            (Split-Path -Leaf $resolvedScratch) -match '^phase2-build-[a-f0-9]{32}$' -and
            (Split-Path -Parent $local) -eq $repo) {
            Remove-Item -LiteralPath $resolvedScratch -Recurse -Force
        }
    }
} finally {
    Pop-Location
}
