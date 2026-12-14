<#
SaatKöprü'yü Galaxy Watch'a Wi-Fi üzerinden kurar ve gereken izinleri verir.
Saate-Yukle.bat'a çift tıkla. Güncellemek için de aynısını çalıştır.
#>
param([string]$Apk = (Join-Path $PSScriptRoot 'SaatKopru.apk'))

$ErrorActionPreference = 'Stop'
$Package = 'com.varyemez.saatkopru'

function Stop-WithMessage([string]$Message) {
    Write-Host "`n$Message" -ForegroundColor Red
    Read-Host 'Kapatmak için Enter'
    exit 1
}

$adbCommand = Get-Command adb -ErrorAction SilentlyContinue
if ($adbCommand) { $Adb = $adbCommand.Source }
else {
    $Adb = @(
        (Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'),
        (Join-Path $PSScriptRoot 'platform-tools\adb.exe'),
        (Join-Path $env:USERPROFILE 'Desktop\Galaxios-TR\platform-tools\adb.exe')
    ) | Where-Object { Test-Path $_ } | Select-Object -First 1
}
if (-not $Adb) { Stop-WithMessage 'adb bulunamadı. platform-tools klasörünü bu dosyanın yanına koy.' }
if (-not (Test-Path $Apk)) { Stop-WithMessage "Uygulama dosyası yok: $Apk" }

function Get-Watch {
    @(& $Adb devices | Select-Object -Skip 1 | Where-Object { $_ -match '^(.+?)\s+device$' } |
        ForEach-Object { $_ -replace '\s+device$' } |
        Where-Object { (& $Adb -s $_ shell getprop ro.build.characteristics) -match 'watch' } |
        Select-Object -First 1)
}

function Read-Address([string]$Prompt) {
    while ($true) {
        $v = (Read-Host $Prompt).Trim()
        if ($v -eq '') { return '' }
        if ($v -match '^\d{1,3}(\.\d{1,3}){3}:\d{1,5}$') { return $v }
        Write-Host 'Şöyle olmalı: 192.168.1.50:37123' -ForegroundColor Yellow
    }
}

$watch = Get-Watch
if (-not $watch) {
    Write-Host @'

Saatte (PC ile aynı Wi-Fi'de):
  Ayarlar > Geliştirici seçenekleri > ADB hata ayıklama ve Kablosuz hata ayıklama AÇIK
'@
    $pair = Read-Address 'Daha önce eşlediysen boş bırakıp Enter. Değilse "Yeni cihaz eşle" ekranındaki IP:port'
    if ($pair) {
        $code = (Read-Host 'Oradaki 6 haneli kod').Trim()
        & $Adb pair $pair $code
    }
    $addr = Read-Address 'Kablosuz hata ayıklama ana ekranındaki IP:port'
    if ($addr) { & $Adb connect $addr | Out-Null }
    $watch = Get-Watch
}
if (-not $watch) { Stop-WithMessage "Saat bağlanmadı. Aynı Wi-Fi'de olduğunu ve Kablosuz hata ayıklamanın açık olduğunu kontrol et." }
Write-Host "`nSaat bulundu: $(& $Adb -s $watch shell getprop ro.product.model)" -ForegroundColor Green

# Galaxios ile SaatKöprü aynı anda iPhone bildirimlerini almaya çalışırsa çakışır
if ((& $Adb -s $watch shell pm list packages com.watchbridge) -match 'com.watchbridge') {
    $answer = Read-Host 'Saatte Galaxios var. İkisi çakışır; Galaxios kaldırılsın mı? (E/H)'
    if ($answer -match '^[eEyY]') { & $Adb -s $watch uninstall com.watchbridge | Out-Null; Write-Host 'Galaxios kaldırıldı (iPhone eşleşmesi kalır).' }
}

& $Adb -s $watch install -r $Apk
if ($LASTEXITCODE -ne 0) {
    Write-Host 'İmza farklı olabilir, eski sürüm kaldırılıp yeniden kuruluyor…' -ForegroundColor Yellow
    & $Adb -s $watch uninstall $Package | Out-Null
    & $Adb -s $watch install $Apk
    if ($LASTEXITCODE -ne 0) { Stop-WithMessage 'Kurulum başarısız. Yukarıdaki mesaja bak.' }
}

foreach ($p in 'BLUETOOTH_CONNECT', 'BLUETOOTH_SCAN', 'BLUETOOTH_ADVERTISE', 'POST_NOTIFICATIONS', 'ACTIVITY_RECOGNITION', 'BODY_SENSORS', 'BODY_SENSORS_BACKGROUND') {
    & $Adb -s $watch shell "pm grant $Package android.permission.$p 2>/dev/null"
}
& $Adb -s $watch shell "pm grant $Package android.permission.health.READ_HEART_RATE 2>/dev/null"
& $Adb -s $watch shell cmd deviceidle whitelist "+$Package" | Out-Null
& $Adb -s $watch shell am start -n "$Package/.MainActivity" | Out-Null

Write-Host "`nKuruldu! SaatKöprü saatte açıldı." -ForegroundColor Green
Write-Host 'İş bitince saatte Kablosuz hata ayıklamayı kapat.'
Read-Host 'Kapatmak için Enter'
