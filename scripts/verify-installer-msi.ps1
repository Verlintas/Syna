param(
    [Parameter(Mandatory = $true)][string]$Msi,
    [Parameter(Mandatory = $true)][string]$ExpectedVersion
)

$ErrorActionPreference = "Stop"

if (-not (Test-Path -LiteralPath $Msi -PathType Leaf)) {
    throw "MSI not found: $Msi"
}

$target = Join-Path $env:RUNNER_TEMP ("syna-msi-verify-" + [guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Force -Path $target | Out-Null

try {
    $arguments = "/a `"$Msi`" /qn TARGETDIR=`"$target`""
    $process = Start-Process msiexec.exe -ArgumentList $arguments -Wait -PassThru
    if ($process.ExitCode -ne 0) {
        throw "MSI administrative install failed with exit code $($process.ExitCode)"
    }

    $app = Get-ChildItem $target -Recurse -Filter "Syna Server.exe" |
        Select-Object -First 1
    if (-not $app) {
        throw "MSI payload is missing Syna Server.exe."
    }

    $server = Get-ChildItem $target -Recurse -Filter "syna-server.exe" |
        Where-Object { $_.FullName -match '[\\/]resources[\\/]syna-server\.exe$' } |
        Select-Object -First 1
    if (-not $server) {
        throw "MSI payload is missing the bundled app/resources/syna-server.exe relay."
    }

    $productVersion = $app.VersionInfo.ProductVersion
    if ($productVersion -and ($productVersion -notlike "$ExpectedVersion*")) {
        throw "MSI app ProductVersion '$productVersion' does not match '$ExpectedVersion'."
    }

    $forbiddenExtensions = @(
        ".db", ".sqlite", ".sqlite3", ".db-wal", ".db-shm", ".db-journal",
        ".jks", ".keystore", ".p12", ".pfx", ".pem", ".key", ".token", ".env"
    )
    $forbiddenNames = @(
        "syna.db", "syna.db-wal", "syna.db-shm", "server-gui.json",
        "admin.token", "key.pem", "backup.json", "mapping.txt",
        "configuration.txt", "seeds.txt", "usage.txt"
    )
    $forbidden = Get-ChildItem $target -Recurse -File -Force | Where-Object {
        $lowerName = $_.Name.ToLowerInvariant()
        $extension = [System.IO.Path]::GetExtension($lowerName)
        ($forbiddenExtensions -contains $extension) -or ($forbiddenNames -contains $lowerName)
    }
    if ($forbidden) {
        $list = ($forbidden | ForEach-Object { $_.FullName }) -join ", "
        throw "MSI payload contains forbidden user-data, secret, or debug files: $list"
    }

    Write-Host "MSI installer verification OK: $($app.FullName)"
    Write-Host "  bundled relay: $($server.FullName)"
    Write-Host "  product version: $productVersion"
}
finally {
    Remove-Item -LiteralPath $target -Recurse -Force -ErrorAction SilentlyContinue
}
