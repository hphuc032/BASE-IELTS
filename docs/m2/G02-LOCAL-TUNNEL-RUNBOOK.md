# G02 Local Tunnel runbook

Build and start the dedicated local stack from the repository root in Windows PowerShell 7.4 or later. Point `JAVA_HOME` at the installed JDK 21. Use the same unique `$state` path for subsequent commands.

```powershell
npm.cmd --prefix frontend ci --offline --no-audit --no-fund
$state = Join-Path $env:TEMP ('base-ielts-local-demo-' + [guid]::NewGuid().ToString('N'))
pwsh -NoProfile -File tools/demo/local-demo.ps1 -Action Build
pwsh -NoProfile -File tools/demo/local-demo.ps1 -Action Start -StateDirectory $state
pwsh -NoProfile -File tools/demo/local-demo.ps1 -Action Status -StateDirectory $state
```

The local browser paths are `http://127.0.0.1:3449/teacher` and `http://127.0.0.1:3449/student`. Staff cookie acceptance uses the public HTTPS origin. External startup requires the signed backend, working anonymous public reads and anonymous Staff denial through Next.js. The acceptance matrix records which of these steps executed.

```powershell
pwsh -NoProfile -File tools/demo/tunnel.ps1 -Action Status
pwsh -NoProfile -File tools/demo/tunnel.ps1 -Action Start -FrontendPort 3449 -CloudflaredPath <verified-cloudflared-exe>
pwsh -NoProfile -File tools/demo/tunnel.ps1 -Action Health
pwsh -NoProfile -File tools/demo/tunnel.ps1 -Action Url
pwsh -NoProfile -File tools/demo/tunnel.ps1 -Action Stop
pwsh -NoProfile -File tools/demo/local-demo.ps1 -Action Stop -StateDirectory $state
```

`Start` refuses to attach to an unverified frontend and only prints a hostname once its HTTPS checks pass. A restarted Quick Tunnel receives a new hostname. Windows system Cloudflare configuration is preserved. The published release provides the binary digest. [Cloudflare binary and checksum](https://github.com/cloudflare/cloudflared/releases/tag/2026.12.0)

For Windows AMD64, obtain the pinned binary without installing a system service.

```powershell
$cloudflared = Join-Path $env:TEMP 'base-ielts-cloudflared-2026.12.0-amd64.exe'
Invoke-WebRequest -Uri 'https://github.com/cloudflare/cloudflared/releases/download/2026.12.0/cloudflared-windows-amd64.exe' -OutFile $cloudflared
if ((Get-FileHash -LiteralPath $cloudflared).Hash -ne 'd0e5ea55d46d0d28e5b55029f5a960b08751594634eb75e43652aeeb0082bcba') {
    throw 'Cloudflared SHA-256 mismatch'
}
```

For the actual HTTPS Staff and Student acceptance, run `pwsh -NoProfile -File tools/demo/verify-demo.ps1 -StateDirectory $state`. It requires an active verified tunnel and the dedicated fixture's Windows-protected synthetic credentials. It writes browser results only to ignored Demo runtime storage. Run this mutating scenario once per fresh fixture. Run native Edge and Narrator acceptance separately for keyboard, announcements, visible focus and 200%/400% zoom.
