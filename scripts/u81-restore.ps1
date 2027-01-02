# Run with pwsh 7 on Windows as the local backup owner. No destination is accepted.
param(
    [Parameter(Mandatory)][ValidatePattern('^u81-[a-f0-9]{12}$')][string]$Batch,
    [Parameter(Mandatory)][string]$PgBin,
    [Parameter(Mandatory)][string]$Jar,
    [Parameter(Mandatory)][string]$GnuBin
)
$ErrorActionPreference = 'Stop'
$timer = [Diagnostics.Stopwatch]::StartNew()
$root = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../../.local')).Path
$vault = Join-Path $root "keys/$Batch"
$work = Join-Path $root "verify/$Batch"
$src = Join-Path $root "backups/$Batch/legacy.pgp"
$gpg = Join-Path $GnuBin 'gpg.exe'
$conf = Join-Path $GnuBin 'gpgconf.exe'
function ConvertTo-GitPath([string]$File) {
    if ($File -notmatch '^([A-Za-z]):\\') { throw 'Expected local drive' }
    '/' + $Matches[1].ToLowerInvariant() + $File.Substring(2).Replace('\','/')
}
$gnupgHome = ConvertTo-GitPath $vault
$encrypted = ConvertTo-GitPath $src
$actual = (Get-FileHash -LiteralPath $src -Algorithm SHA256).Hash
$expected = [IO.File]::ReadAllText((Join-Path $vault 'digest.sha256')).Trim()
if ($expected -notmatch '^[0-9a-f]{64}$' -or $actual -ne $expected) { throw 'Ciphertext checksum mismatch' }
foreach ($folder in @($vault,$work,(Split-Path $src))) {
    $acl = Get-Acl -LiteralPath $folder
    if (!$acl.AreAccessRulesProtected -or ((Get-Item -LiteralPath $folder).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        throw 'Expected a private local directory'
    }
    $allowed = @([Security.Principal.WindowsIdentity]::GetCurrent().User.Value,'S-1-5-18')
    foreach ($entry in $acl.GetAccessRules($true,$true,[Security.Principal.SecurityIdentifier])) {
        if ($entry.IdentityReference.Value -notin $allowed) { throw 'Unexpected directory access' }
    }
}
$env:TEMP = $env:TMP = $work
$env:PG_BIN = (Resolve-Path -LiteralPath $PgBin).Path
$env:P01_JAR = (Resolve-Path -LiteralPath $Jar).Path
$OutputEncoding = [Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
try {
    $bytes = [Security.Cryptography.ProtectedData]::Unprotect([IO.File]::ReadAllBytes((Join-Path $vault 'unlock.dpapi')),
        $null,[Security.Cryptography.DataProtectionScope]::CurrentUser)
    $archive = [Text.Encoding]::ASCII.GetString($bytes) | & $gpg --homedir $gnupgHome --batch --pinentry-mode loopback --passphrase-fd 0 --decrypt $encrypted 2>$null
    if ($LASTEXITCODE -ne 0 -or !$archive) { throw 'OpenPGP verification failed' }
    Write-Output 'Ciphertext SHA-256, DPAPI and OpenPGP OK'
    $archive | & node (Join-Path $PSScriptRoot 'u81-restore.mjs')
    if ($LASTEXITCODE -ne 0) { throw 'Local validation failed' }
    if ((Get-FileHash -LiteralPath $src -Algorithm SHA256).Hash -ne $expected) { throw 'Input changed' }
    Write-Output "Total elapsed including key retrieval and decryption: $($timer.Elapsed.TotalSeconds) s"
} finally {
    if ($bytes) { [Array]::Clear($bytes,0,$bytes.Length) }
    $archive = $null
    & $conf --homedir $gnupgHome --kill gpg-agent
}
