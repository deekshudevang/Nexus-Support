param(
    [string]$HostName,
    [string]$CertPath,
    [switch]$Help
)

if ($Help -or ([string]::IsNullOrWhiteSpace($HostName) -and [string]::IsNullOrWhiteSpace($CertPath))) {
    Write-Output "Usage:"
    Write-Output "  .\scripts\compute_spki_pin.ps1 -HostName api.example.com"
    Write-Output "  .\scripts\compute_spki_pin.ps1 -CertPath .\backup-leaf.pem"
    if ($Help) { exit 0 } else { exit 1 }
}

if (-not (Get-Command openssl -ErrorAction SilentlyContinue)) {
    Write-Error "openssl is required to compute SPKI pins."
    exit 1
}

if (-not [string]::IsNullOrWhiteSpace($HostName)) {
    $target = if ($HostName.Contains(":")) { $HostName } else { "${HostName}:443" }
    $sniHost = $target.Split(":")[0]
    $certPem = "" | openssl s_client -servername $sniHost -connect $target 2>$null
    $pubPem = $certPem | openssl x509 -pubkey -noout
    $hashB64 = $pubPem | openssl pkey -pubin -outform der | openssl dgst -sha256 -binary | openssl base64 -A
    Write-Output "MESHLINK_TLS_HOST=$sniHost"
    Write-Output "sha256/$hashB64"
} else {
    if (-not (Test-Path $CertPath)) {
        Write-Error "Certificate file not found: $CertPath"
        exit 1
    }
    $hashB64 = openssl x509 -in $CertPath -pubkey -noout | openssl pkey -pubin -outform der | openssl dgst -sha256 -binary | openssl base64 -A
    Write-Output "sha256/$hashB64"
}
