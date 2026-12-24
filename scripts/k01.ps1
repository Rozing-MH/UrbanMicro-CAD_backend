param(
    [string]$Jar = "$PSScriptRoot/../target/urbanmicro-cad-backend-0.1.0.jar"
)

# Check a fresh Maven package against the current source tree without extracting it.
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$resources = Join-Path $PSScriptRoot '../src/main/resources'
$configs = @('application.yml', 'application-prod.yml')

function Test-ReleaseArchive([string]$Path, [string]$Prefix) {
    $archive = [IO.Compression.ZipFile]::OpenRead((Resolve-Path -LiteralPath $Path).Path)
    try {
        $allowed = $configs | ForEach-Object { "$Prefix$_" }
        foreach ($entry in $archive.Entries) {
            $name = $entry.FullName
            if ($name -match '(^|/)(application[^/]*\.(yml|yaml|properties)(\..*)?|\.env[^/]*|schema-h2\.sql|h2-[^/]*\.jar)$' -and
                $name -cnotin $allowed) {
                throw 'Unexpected configuration or test dependency in release archive'
            }
        }
        foreach ($config in $configs) {
            $entries = @($archive.Entries | Where-Object FullName -CEQ "$Prefix$config")
            if ($entries.Count -ne 1) { throw "Expected exactly one $config" }
            $stream = $entries[0].Open()
            try {
                $actual = (Get-FileHash -InputStream $stream -Algorithm SHA256).Hash
                $expected = (Get-FileHash -LiteralPath (Join-Path $resources $config) -Algorithm SHA256).Hash
                if ($actual -ne $expected) { throw "Packaged $config differs from source" }
            } finally {
                $stream.Dispose()
            }
        }
    } finally {
        $archive.Dispose()
    }
}

Test-ReleaseArchive $Jar 'BOOT-INF/classes/'
Test-ReleaseArchive "$Jar.original" ''
Write-Output 'K01: both archives match the main and prod configuration files.'
