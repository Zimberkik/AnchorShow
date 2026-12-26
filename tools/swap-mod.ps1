# Тихий переключатель jar'ов Anchor Show: ждёт, пока Minecraft закроется,
# потом активирует новую версию (.jar.new -> .jar) и убирает все прочие в old\.
# Запускается скрыто, следы пишет в tools\swap-mod.log.

$mods = "C:\Users\NAVI\AppData\Roaming\PrismLauncher\instances\PvP 1.21.11\minecraft\mods"
$old  = "C:\ERA 3.6\AnchorShow\old"
$log  = "C:\ERA 3.6\AnchorShow\tools\swap-mod.log"
$keep = "anchorshow-1.9.0+1.21.11.jar"

function Write-Log($msg) {
    "$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss') $msg" | Add-Content -Path $log -Encoding utf8
}

Write-Log "watcher start"

# Ждём, пока не останется ни одного java-процесса (Minecraft держит jar залоченным)
while ($true) {
    $busy = Get-Process java, javaw -ErrorAction SilentlyContinue
    if (-not $busy) { break }
    Start-Sleep -Seconds 5
}

Start-Sleep -Seconds 3
Write-Log "game closed, swapping"

# 1) активируем новую версию
Get-ChildItem -LiteralPath $mods -Filter "anchorshow-*.jar.new" -ErrorAction SilentlyContinue | ForEach-Object {
    $target = Join-Path $mods ($_.Name -replace '\.new$', '')
    try {
        Move-Item -LiteralPath $_.FullName -Destination $target -Force -ErrorAction Stop
        Write-Log "activated $(Split-Path $target -Leaf)"
    } catch {
        Write-Log "FAILED activate $($_.Name): $($_.Exception.Message)"
    }
}

# 2) всё лишнее — в old\
Get-ChildItem -LiteralPath $mods -Filter "anchorshow-*.jar" -ErrorAction SilentlyContinue |
    Where-Object { $_.Name -ne $keep } |
    ForEach-Object {
        try {
            Move-Item -LiteralPath $_.FullName -Destination (Join-Path $old $_.Name) -Force -ErrorAction Stop
            Write-Log "archived $($_.Name)"
        } catch {
            Write-Log "FAILED archive $($_.Name): $($_.Exception.Message)"
        }
    }

Write-Log ("final: " + ((Get-ChildItem -LiteralPath $mods -Filter "anchorshow-*" -ErrorAction SilentlyContinue |
    ForEach-Object { $_.Name }) -join ", "))
Write-Log "watcher done"
