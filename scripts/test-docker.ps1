# Runs Maven tests only against the disposable stockos_test database on local
# Docker PostgreSQL. This script never uses DB_URL or Supabase credentials.
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$keys = @("STOCKOS_TEST_DB_URL", "STOCKOS_TEST_DB_USERNAME", "STOCKOS_TEST_DB_PASSWORD")
$old = @{}
$testDatabase = 'stockos_test_' + [Guid]::NewGuid().ToString('N')
$created = $false
foreach ($key in $keys) {
    $old[$key] = [Environment]::GetEnvironmentVariable($key, "Process")
}

Push-Location $root
try {
    & docker compose up -d --wait db
    if ($LASTEXITCODE -ne 0) { throw "Docker PostgreSQL nao iniciou." }

    $binding = (& docker compose port db 5432 | Out-String).Trim()
    if ($LASTEXITCODE -ne 0 -or $binding -notmatch '^127\.0\.0\.1:(\d+)$') {
        throw "Porta do banco local nao encontrada: $binding"
    }
    $localPort = $Matches[1]

    # Read credentials from the running local container without printing them.
    $password = (& docker compose exec -T db printenv POSTGRES_PASSWORD | Out-String).Trim()
    if ($LASTEXITCODE -ne 0 -or [string]::IsNullOrWhiteSpace($password)) {
        throw "Senha do container PostgreSQL nao encontrada."
    }

    # Um banco novo por execução evita reaproveitar históricos Flyway de outras branches.
    & docker compose exec -T db createdb -U stockos_local $testDatabase
    if ($LASTEXITCODE -ne 0) { throw "Nao foi possivel criar o banco temporario de testes." }
    $created = $true
    $env:STOCKOS_TEST_DB_URL = "jdbc:postgresql://127.0.0.1:$localPort/$testDatabase"
    $env:STOCKOS_TEST_DB_USERNAME = "stockos_local"
    $env:STOCKOS_TEST_DB_PASSWORD = $password

    Write-Host "Executando testes apenas em PostgreSQL Docker local ($testDatabase)."
    & mvn -B test
    if ($LASTEXITCODE -ne 0) { throw "Testes Maven falharam (exit code: $LASTEXITCODE)." }
}
finally {
    # Remove exclusivamente o banco criado por esta execução, nunca stockos_dev ou stockos_test.
    try {
        if ($created) {
            & docker compose exec -T db dropdb -U stockos_local --if-exists --force $testDatabase
            if ($LASTEXITCODE -ne 0) { Write-Warning "Banco temporario preservado para limpeza manual: $testDatabase" }
        }
    } finally {
    foreach ($key in $keys) {
        [Environment]::SetEnvironmentVariable($key, $old[$key], "Process")
    }
    Pop-Location
    }
}
