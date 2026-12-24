# Starts the OFPS backend for local development with secrets loaded from the
# repo-root .env.
#
# Why this exists: application.properties resolves ${DB_PASSWORD}, ${JWT_SECRET},
# ${TWO_FACTOR_ENCRYPTION_KEY}, ${MAIL_USER} and ${MAIL_PASS} with no fallback (the
# hardcoded fallback values that used to live inline in application.properties were
# removed 2026-09-08 — they were public in git history, defeating the point of a
# secret), so `mvnw spring-boot:run` on its own dies with an unresolved-placeholder
# error unless those are already exported. launch.json used to pass
# `-Dspring-boot.run.profiles=local`, but application-local.properties has never
# existed in the repo, so the documented way to start the backend did not work.
# Starting the backend any other way (an IDE run configuration, a bare `mvnw
# spring-boot:run`) skips this file entirely and will fail the same way unless that
# other launcher also exports every value below first.
#
# .env is gitignored and already holds every value the app needs, so it is the single
# source of truth. Copying the same secrets into application-local.properties would
# create a second copy to keep in sync, and it would silently drift the day one is
# updated and the other is not.
#
# ASCII ONLY, deliberately: Windows PowerShell 5.1 reads a UTF-8 file with no BOM as
# ANSI, which turns a UTF-8 em-dash into bytes containing a smart closing quote. The
# parser treats that as a string terminator and the whole script fails to parse.
#
# Usage:  .\run-local.ps1
#         .\run-local.ps1 "-Dspring-boot.run.arguments=--server.port=8081"

$ErrorActionPreference = 'Stop'

$envFile = Join-Path $PSScriptRoot '..\.env'
if (-not (Test-Path $envFile)) {
    Write-Error "Missing $envFile. Copy .env.example to .env and fill in the values."
    exit 1
}

# KEY=VALUE lines only; blank lines and # comments are skipped. Split on the FIRST
# '=' so base64 secrets containing '=' survive intact.
Get-Content $envFile |
    Where-Object { $_ -match '^\s*[A-Za-z_][A-Za-z0-9_]*\s*=' } |
    ForEach-Object {
        $parts = $_ -split '=', 2
        $name  = $parts[0].Trim()
        $value = $parts[1].Trim().Trim('"').Trim("'")
        Set-Item -Path "Env:$name" -Value $value
    }

# Fail loudly and early rather than 30 seconds into a Hikari connection timeout, or
# worse, a cryptic "Could not resolve placeholder 'JWT_SECRET'" from deep inside
# Spring's context startup.
foreach ($required in 'DB_PASSWORD', 'SPRING_DATASOURCE_URL') {
    if ([string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($required))) {
        Write-Error "$required is not set in .env. The backend cannot reach the database."
        exit 1
    }
}
# Two-factor sign-in is OFF unless TWO_FACTOR_ENABLED=true, and the key is only needed then.
$required2fa = @('JWT_SECRET')
if ($env:TWO_FACTOR_ENABLED -eq 'true') { $required2fa += 'TWO_FACTOR_ENCRYPTION_KEY' }
foreach ($required in $required2fa) {
    if ([string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($required))) {
        Write-Error "$required is not set in .env. Login and 2FA will not work without it."
        exit 1
    }
}

Push-Location $PSScriptRoot
try {
    Write-Host "[run-local] Loaded environment from .env; starting backend..." -ForegroundColor Cyan
    & (Join-Path $PSScriptRoot 'mvnw.cmd') spring-boot:run @args
    exit $LASTEXITCODE
} finally {
    Pop-Location
}
