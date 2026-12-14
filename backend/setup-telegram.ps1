$ErrorActionPreference = "Stop"
$backendDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$envFile = Join-Path $backendDir ".env"

if (-not (Test-Path $envFile)) {
    Write-Error "File backend/.env non trovato."
    exit 1
}

$lines = Get-Content $envFile
$token = ""
foreach ($raw in $lines) {
    $line = $raw.Trim()
    if ($line -and -not $line.StartsWith("#") -and $line.StartsWith("TELEGRAM_BOT_TOKEN=")) {
        $token = $line.Substring("TELEGRAM_BOT_TOKEN=".Length).Trim()
        break
    }
}

if ([string]::IsNullOrWhiteSpace($token)) {
    Write-Host "Incolla prima TELEGRAM_BOT_TOKEN=... dentro backend/.env e salva."
    exit 1
}

try {
    $updates = Invoke-RestMethod -Method Get -Uri ("https://api.telegram.org/bot" + $token + "/getUpdates") -TimeoutSec 10
} catch {
    Write-Error "Impossibile contattare Telegram API: verifica che il token in backend/.env sia corretto."
    exit 1
}

if (-not $updates.ok) {
    Write-Error "Telegram ha rifiutato la richiesta: verifica il token in backend/.env."
    exit 1
}

$chatId = $null
if ($updates.result) {
    for ($i = $updates.result.Count - 1; $i -ge 0; $i--) {
        $item = $updates.result[$i]
        if ($item.message -and $item.message.chat -and $item.message.chat.id) {
            $chatId = [string]$item.message.chat.id
            break
        }
        if ($item.callback_query -and $item.callback_query.message -and $item.callback_query.message.chat -and $item.callback_query.message.chat.id) {
            $chatId = [string]$item.callback_query.message.chat.id
            break
        }
    }
}

if ([string]::IsNullOrWhiteSpace($chatId)) {
    Write-Host "Nessun messaggio trovato. Apri il tuo bot su Telegram, premi Avvia (o scrivigli 'ciao'), poi rilancia questo script."
    exit 1
}

$updated = @()
$foundChat = $false
foreach ($raw in $lines) {
    if ($raw.Trim().StartsWith("TELEGRAM_CHAT_ID=")) {
        $updated += "TELEGRAM_CHAT_ID=$chatId"
        $foundChat = $true
    } else {
        $updated += $raw
    }
}
if (-not $foundChat) {
    $updated += "TELEGRAM_CHAT_ID=$chatId"
}
Set-Content -Path $envFile -Value $updated -Encoding UTF8

try {
    $payload = @{
        chat_id = $chatId
        text = "SIMULAZIONE - Bot Telegram collegato al desk di trading!"
    } | ConvertTo-Json
    $utf8Body = [System.Text.Encoding]::UTF8.GetBytes($payload)
    Invoke-RestMethod -Method Post -Uri ("https://api.telegram.org/bot" + $token + "/sendMessage") -ContentType "application/json; charset=utf-8" -Body $utf8Body -TimeoutSec 10 | Out-Null
} catch {
    Write-Warning "Chat ID salvato ($chatId), ma invio del messaggio di prova non riuscito."
    exit 0
}

Write-Host "Collegamento completato! Chat ID salvato in backend/.env ($chatId) e messaggio di prova inviato su Telegram."
