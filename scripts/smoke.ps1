<#
.SYNOPSIS
  Prueba de humo de Convx para Windows: abre la app empaquetada con datos de prueba y recorre lo que hace una
  persona (música local, reproducir, cerrar con la X, icono junto al reloj, menú, doble clic, actualización,
  salir), comprobando cada paso con el estado de la app y con las ventanas reales de Windows.

.DESCRIPTION
  No toca tus datos ni tu Convx instalado: usa una carpeta de datos temporal (CONVX_DATA_DIR), un GitHub falso
  local para la actualización (CONVX_UPDATE_API) y el control remoto de la app (CONVX_SMOKE_DIR, ver
  DesktopSmoke.kt). No mueve el ratón ni usa el teclado. Suena un tono muy bajo durante unos segundos.

  Resultado: tabla de pasos, capturas y registro en %TEMP%\convx-smoke\<fecha>. Sale con código 0 si todo pasa.

.PARAMETER Target
  app (por defecto): la app empaquetada (createDistributable), como la instala el .exe.
  dev: la app en modo desarrollo (:desktopHost:run).

.PARAMETER Exe
  Probar un Convx.exe ya existente (p. ej. el instalado) en lugar de compilar.

.PARAMETER SkipBuild
  No recompilar la app empaquetada (usa la última de build/compose/binaries/main/app).

.PARAMETER Online
  Añade un paso con red: buscar en YouTube Music y reproducir.

.PARAMETER Keep
  Conservar la carpeta de la prueba aunque todo pase.

.EXAMPLE
  .\scripts\smoke.ps1
  .\scripts\smoke.ps1 -Online
  .\scripts\smoke.ps1 -Exe "$env:LOCALAPPDATA\Convx\Convx.exe"
#>
param(
    [ValidateSet('app', 'dev')] [string]$Target = 'app',
    [string]$Exe,
    [switch]$SkipBuild,
    [switch]$Online,
    [switch]$Keep
)

$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.Encoding]::UTF8
$Root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$Utf8 = New-Object Text.UTF8Encoding $false

# ---------------------------------------------------------------- Windows (ventanas, capturas)
Add-Type -ReferencedAssemblies System.Drawing @"
using System; using System.Collections.Generic; using System.Runtime.InteropServices; using System.Text;
public static class SmokeWin {
    delegate bool EnumProc(IntPtr h, IntPtr l);
    [DllImport("user32.dll")] static extern bool EnumWindows(EnumProc p, IntPtr l);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern int GetWindowText(IntPtr h, StringBuilder s, int n);
    [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr h, out uint p);
    [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr h);
    [DllImport("user32.dll")] public static extern bool PostMessage(IntPtr h, uint m, IntPtr w, IntPtr l);
    [DllImport("user32.dll")] static extern bool PrintWindow(IntPtr h, IntPtr dc, uint flags);
    [StructLayout(LayoutKind.Sequential)] public struct RECT { public int Left, Top, Right, Bottom; }
    [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr h, out RECT r);

    // Top-level windows of a process whose title starts with the given text.
    public static IntPtr[] Find(uint pid, string title) {
        var found = new List<IntPtr>();
        EnumWindows((h, l) => {
            uint owner; GetWindowThreadProcessId(h, out owner);
            if (owner == pid) {
                var text = new StringBuilder(256); GetWindowText(h, text, 256);
                if (text.ToString().StartsWith(title)) found.Add(h);
            }
            return true;
        }, IntPtr.Zero);
        return found.ToArray();
    }

    public static bool Capture(IntPtr h, string path) {
        RECT r; GetWindowRect(h, out r);
        int w = r.Right - r.Left, ht = r.Bottom - r.Top;
        if (w <= 0 || ht <= 0) return false;
        using (var bmp = new System.Drawing.Bitmap(w, ht))
        using (var g = System.Drawing.Graphics.FromImage(bmp)) {
            IntPtr dc = g.GetHdc();
            bool ok = PrintWindow(h, dc, 2); // PW_RENDERFULLCONTENT: also GPU-drawn content
            g.ReleaseHdc(dc);
            if (ok) bmp.Save(path, System.Drawing.Imaging.ImageFormat.Png);
            return ok;
        }
    }
}
"@
Add-Type -AssemblyName System.Drawing, System.Windows.Forms

# ---------------------------------------------------------------- Carpeta de la prueba
$Stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$Work = Join-Path $env:TEMP "convx-smoke\$Stamp"
$DataDir = Join-Path $Work 'data'
$SmokeDir = Join-Path $Work 'control'
$MusicDir = Join-Path $Work 'music'
$Shots = Join-Path $Work 'capturas'
# Carpeta con tilde: las rutas con acentos ya rompieron las carátulas una vez.
$AlbumDir = Join-Path $MusicDir ("$([char]0xC1)lbum de prueba")
New-Item -ItemType Directory -Force $DataDir, $SmokeDir, $AlbumDir, $Shots | Out-Null
$Commands = Join-Path $SmokeDir 'commands.txt'
$StateFile = Join-Path $SmokeDir 'state.json'
[IO.File]::WriteAllText($Commands, '', $Utf8)

function New-TestTone([string]$Path, [int]$Seconds) {
    # WAV mono de 16 bits con un tono de 220 Hz muy bajo (-40 dB): la prueba suena, pero apenas se oye.
    $rate = 44100; $samples = $rate * $Seconds
    $stream = [IO.File]::Create($Path); $w = New-Object IO.BinaryWriter $stream
    $w.Write([Text.Encoding]::ASCII.GetBytes('RIFF')); $w.Write([int](36 + $samples * 2))
    $w.Write([Text.Encoding]::ASCII.GetBytes('WAVEfmt ')); $w.Write([int]16); $w.Write([int16]1); $w.Write([int16]1)
    $w.Write([int]$rate); $w.Write([int]($rate * 2)); $w.Write([int16]2); $w.Write([int16]16)
    $w.Write([Text.Encoding]::ASCII.GetBytes('data')); $w.Write([int]($samples * 2))
    $buffer = New-Object byte[] ($samples * 2)
    for ($i = 0; $i -lt $samples; $i++) {
        $v = [int16](328 * [Math]::Sin(2 * [Math]::PI * 220 * $i / $rate))
        $buffer[2 * $i] = [byte]($v -band 0xFF); $buffer[2 * $i + 1] = [byte](($v -shr 8) -band 0xFF)
    }
    $w.Write($buffer); $w.Close()
}
New-TestTone (Join-Path $AlbumDir 'Pista de prueba.wav') 120
$cover = New-Object Drawing.Bitmap 300, 300
$g = [Drawing.Graphics]::FromImage($cover); $g.Clear([Drawing.Color]::FromArgb(255, 45, 85)); $g.Dispose()
$cover.Save((Join-Path $AlbumDir 'cover.jpg'), [Drawing.Imaging.ImageFormat]::Jpeg); $cover.Dispose()

# ---------------------------------------------------------------- GitHub falso (actualización)
$probe = New-Object Net.Sockets.TcpListener ([Net.IPAddress]::Loopback, 0); $probe.Start()
$Port = $probe.LocalEndpoint.Port; $probe.Stop()
$fakeInstaller = [Text.Encoding]::ASCII.GetBytes(('instalador falso de Convx ' * 2000))
$fakeSha = -join ([Security.Cryptography.SHA256]::Create().ComputeHash($fakeInstaller) | ForEach-Object { $_.ToString('x2') })
$release = @{
    tag_name = 'v99.0.0'; name = 'Convx 99.0.0'; body = 'Version de prueba (smoke test).'; draft = $false; prerelease = $false
    html_url = "http://127.0.0.1:$Port/release"
    assets = @(@{ name = 'Convx-99.0.0.exe'; size = $fakeInstaller.Length; digest = "sha256:$fakeSha"; browser_download_url = "http://127.0.0.1:$Port/Convx-99.0.0.exe" })
} | ConvertTo-Json -Depth 4
$server = Start-Job -ArgumentList $Port, $release, $fakeInstaller -ScriptBlock {
    param($port, $release, $installer)
    $listener = New-Object Net.HttpListener; $listener.Prefixes.Add("http://127.0.0.1:$port/"); $listener.Start()
    while ($true) {
        $context = $listener.GetContext()
        if ($context.Request.Url.AbsolutePath -like '*/releases/latest') {
            $bytes = [Text.Encoding]::UTF8.GetBytes($release); $context.Response.ContentType = 'application/json'
        } elseif ($context.Request.Url.AbsolutePath -eq '/Convx-99.0.0.exe') {
            $bytes = [byte[]]$installer; $context.Response.ContentType = 'application/octet-stream'
        } else { $bytes = @(); $context.Response.StatusCode = 404 }
        $context.Response.ContentLength64 = $bytes.Length
        if ($bytes.Length -gt 0) { $context.Response.OutputStream.Write($bytes, 0, $bytes.Length) }
        $context.Response.Close()
    }
}

# ---------------------------------------------------------------- Compilar y arrancar
if (-not $env:JAVA_HOME) {
    $jdk = Get-ChildItem 'C:\Program Files\Microsoft' -Directory -Filter 'jdk-21*' -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($jdk) { $env:JAVA_HOME = $jdk.FullName } else { throw 'Falta JDK 21: define JAVA_HOME.' }
}
$gradle = Join-Path $Root 'gradlew.bat'
$kmp = Join-Path $Root 'clients\kmp'
if ($Exe) {
    $Target = 'app'
} elseif ($Target -eq 'app') {
    $Exe = Join-Path $kmp 'desktopHost\build\compose\binaries\main\app\Convx\Convx.exe'
    if (-not $SkipBuild -or -not (Test-Path $Exe)) {
        Write-Host 'Compilando la app empaquetada (createDistributable)...'
        & $gradle -p $kmp ':desktopHost:createDistributable' --console=plain -q
        if ($LASTEXITCODE -ne 0) { throw 'createDistributable falló.' }
    }
}

$env:CONVX_DATA_DIR = $DataDir
$env:CONVX_SMOKE_DIR = $SmokeDir
$env:CONVX_UPDATE_API = "http://127.0.0.1:$Port"
$launched = @()
function Start-Convx {
    if ($Target -eq 'dev') {
        $log = Join-Path $Work 'gradle-run.log'
        return Start-Process -FilePath $gradle -WindowStyle Hidden -PassThru -RedirectStandardOutput $log -ArgumentList @(
            '-p', "`"$kmp`"", ':desktopHost:run', '-Pconvx.buildDirName=build-smoke', '--console=plain')
    }
    return Start-Process -FilePath $Exe -PassThru
}

# ---------------------------------------------------------------- Ayudas de los pasos
$Results = New-Object System.Collections.ArrayList
$Failed = 0

function Get-State {
    for ($i = 0; $i -lt 5; $i++) {
        try { return [IO.File]::ReadAllText($StateFile, $Utf8) | ConvertFrom-Json } catch { Start-Sleep -Milliseconds 100 }
    }
    return $null
}

function Wait-Until([scriptblock]$Condition, [int]$Seconds, [string]$What) {
    $deadline = (Get-Date).AddSeconds($Seconds)
    while ((Get-Date) -lt $deadline) {
        $s = Get-State
        if ($s -and (& $Condition $s)) { return $s }
        Start-Sleep -Milliseconds 250
    }
    $last = Get-State
    $summary = if ($last) { $last | Select-Object mainVisible, page, tray, playback, local, update, counters | ConvertTo-Json -Compress -Depth 4 } else { 'sin state.json' }
    throw "No pasó en $Seconds s: $What. Estado: $summary"
}

function Send-Command([string]$Line) {
    $before = @((Get-State).commands).Count
    [IO.File]::AppendAllText($Commands, "$Line`n", $Utf8)
    $s = Wait-Until { param($s) @($s.commands).Count -gt $before } 10 "la app ejecuta «$Line»"
    $result = @($s.commands)[$before]
    if ($result -notlike 'ok *') { throw "«$Line»: $result" }
}

function Get-Windows([string]$Title) {
    $s = Get-State
    if (-not $s) { return @() }
    return @([SmokeWin]::Find([uint32]$s.pid, $Title) | Where-Object { [SmokeWin]::IsWindowVisible($_) })
}

function Save-Shot([string]$Title, [string]$Name) {
    $window = @(Get-Windows $Title) | Select-Object -First 1
    if ($window) { [void][SmokeWin]::Capture($window, (Join-Path $Shots "$Name.png")) }
}

function Step([string]$Name, [scriptblock]$Body) {
    $started = Get-Date
    try {
        $detail = & $Body
        $ok = $true
    } catch {
        $detail = $_.Exception.Message
        $ok = $false
        $script:Failed++
    }
    $seconds = [Math]::Round(((Get-Date) - $started).TotalSeconds, 1)
    [void]$Results.Add([pscustomobject]@{ Paso = $Name; Resultado = $(if ($ok) { 'OK' } else { 'FALLA' }); Segundos = $seconds; Detalle = "$detail" })
    $color = if ($ok) { 'Green' } else { 'Red' }
    Write-Host ("[{0}] {1} ({2} s) {3}" -f $(if ($ok) { 'OK' } else { 'FALLA' }), $Name, $seconds, $detail) -ForegroundColor $color
}

$MainTitle = 'Convx (prueba)'
$PanelTitle = 'Convx: mini reproductor'

# ---------------------------------------------------------------- Pasos
Write-Host "Prueba de humo ($Target) en $Work"
try {
    $launched += Start-Convx

    Step 'Arranca y muestra la ventana' {
        $s = Wait-Until { param($s) $s.mainVisible -eq $true -and $s.tray.added -eq $true } 180 'ventana e icono listos'
        Wait-Until { param($s) @(Get-Windows $MainTitle).Count -eq 1 } 30 'ventana «Convx (prueba)» visible' | Out-Null
        Save-Shot $MainTitle '01-arranque'
        "versión $($s.version), pid $($s.pid)"
    }

    if ($Target -eq 'app') {
        Step 'Abrirla otra vez no crea otra copia' {
            $second = Start-Process -FilePath $Exe -PassThru
            if (-not $second.WaitForExit(30000)) { throw 'la segunda copia sigue abierta tras 30 s' }
            Start-Sleep -Seconds 1
            $windows = @(Get-Windows $MainTitle).Count
            if ($windows -ne 1) { throw "hay $windows ventanas principales" }
            'la segunda copia se cerró y quedó una sola ventana'
        }
    }

    Step 'Música local: escanea y muestra la carátula' {
        Send-Command "local-folder $MusicDir"
        Wait-Until { param($s) $s.local.tracks -ge 1 -and $s.local.scanning -eq $false } 60 'escaneo con 1 pista' | Out-Null
        $s = Get-State
        if ($s.local.withCover -lt 1) { throw 'la pista no tiene carátula (cover.jpg de la carpeta)' }
        Send-Command 'page LOCAL'
        Wait-Until { param($s) $s.counters.'artwork.ok.file' -ge 1 } 20 'Coil carga la carátula local (file:)' | Out-Null
        Start-Sleep -Seconds 1
        Save-Shot $MainTitle '02-musica-local'
        $s = Get-State
        if ($s.counters.'artwork.error.file') { throw "Coil falló $($s.counters.'artwork.error.file') carátula(s) locales" }
        'carpeta con tilde, carátula cargada por Coil'
    }

    Step 'Reproduce la pista local' {
        Send-Command 'play-local'
        $s = Wait-Until { param($s) $s.playback.isPlaying -eq $true -and $s.playback.positionMs -gt 1000 } 30 'suena y avanza'
        "«$($s.playback.title)» en $($s.playback.positionMs) ms"
    }

    Step 'Cerrar con la X: sigue sonando junto al reloj' {
        $window = @(Get-Windows $MainTitle)[0]
        [void][SmokeWin]::PostMessage($window, 0x0010, [IntPtr]::Zero, [IntPtr]::Zero) # WM_CLOSE, lo mismo que la X
        $s = Wait-Until { param($s) $s.mainVisible -eq $false } 10 'la ventana se esconde'
        if (@(Get-Windows $MainTitle).Count -ne 0) { throw 'la ventana sigue visible para Windows' }
        $position = $s.playback.positionMs
        Start-Sleep -Seconds 2
        $s = Get-State
        if (-not $s.playback.isPlaying -or $s.playback.positionMs -le $position) { throw 'la música se detuvo al cerrar' }
        'ventana escondida, la música avanza'
    }

    Step 'Un clic en el icono abre el mini reproductor (ventana cerrada)' {
        Send-Command 'tray-click'
        Wait-Until { param($s) $s.tray.panelOpen -eq $true } 5 'panel abierto' | Out-Null
        Wait-Until { param($s) @(Get-Windows $PanelTitle).Count -eq 1 } 5 'panel visible para Windows' | Out-Null
        $panel = @(Get-Windows $PanelTitle)[0]
        $rect = New-Object SmokeWin+RECT; [void][SmokeWin]::GetWindowRect($panel, [ref]$rect)
        $area = [Windows.Forms.Screen]::PrimaryScreen.WorkingArea
        if ($rect.Right -lt $area.Right - 60 -or $rect.Bottom -lt $area.Bottom - 60) { throw "el panel no está junto al reloj ($($rect.Left),$($rect.Top))" }
        Start-Sleep -Milliseconds 800
        Save-Shot $PanelTitle '03-mini-reproductor'
        "panel en $($rect.Left),$($rect.Top)"
    }

    Step 'Otro clic en el icono lo cierra' {
        Send-Command 'tray-click'
        Wait-Until { param($s) $s.tray.panelOpen -eq $false -and @(Get-Windows $PanelTitle).Count -eq 0 } 5 'panel cerrado' | Out-Null
        'cerrado'
    }

    Step 'Clic derecho: menú con pausa y reanudar' {
        $s = Get-State
        $menu = @($s.tray.menu)
        foreach ($label in 'Abrir Convx', 'Pausar', 'Siguiente', 'Anterior', 'Salir') {
            if (-not ($menu | Where-Object { $_ -eq $label -or $_ -eq "($label)" })) { throw "falta «$label» en el menú: $($menu -join ', ')" }
        }
        Send-Command 'tray-menu Pausar'
        Wait-Until { param($s) $s.playback.isPlaying -eq $false } 5 'pausa' | Out-Null
        Wait-Until { param($s) @($s.tray.menu) -contains 'Reproducir' } 5 'el menú ofrece «Reproducir»' | Out-Null
        Send-Command 'tray-menu Reproducir'
        Wait-Until { param($s) $s.playback.isPlaying -eq $true } 10 'vuelve a sonar' | Out-Null
        "menú: $($menu -join ', ')"
    }

    Step 'Doble clic abre la ventana sin mostrar el panel' {
        Send-Command 'tray-double'
        $deadline = (Get-Date).AddSeconds(3)
        while ((Get-Date) -lt $deadline) {
            if (@(Get-Windows $PanelTitle).Count -gt 0) { throw 'el panel apareció con el doble clic' }
            Start-Sleep -Milliseconds 100
        }
        Wait-Until { param($s) $s.mainVisible -eq $true -and @(Get-Windows $MainTitle).Count -eq 1 } 5 'ventana visible' | Out-Null
        'ventana de vuelta, el panel nunca apareció'
    }

    Step 'Encuentra la actualización y la descarga verificada' {
        Wait-Until { param($s) "$($s.update)" -eq 'Available 99.0.0' } 60 'aviso de la versión 99.0.0' | Out-Null
        Start-Sleep -Seconds 1
        Save-Shot $MainTitle '04-actualizacion'
        Send-Command 'update-download'
        Wait-Until { param($s) "$($s.update)" -eq 'ReadyToInstall 99.0.0' } 30 'descarga con SHA-256 correcto' | Out-Null
        'ofrecida, descargada y verificada (no se instala)'
    }

    if ($Online) {
        Step 'Con red: busca y reproduce en YouTube Music' {
            Send-Command 'play Daft Punk Get Lucky'
            $s = Wait-Until { param($s) $s.playback.isPlaying -eq $true -and $s.playback.title -ne 'Pista de prueba' -and $s.playback.positionMs -gt 2000 } 90 'suena una canción de YouTube Music'
            Send-Command 'tray-menu Pausar'
            "«$($s.playback.title)»"
        }
    }

    Step 'Salir desde el menú cierra la app' {
        $appPid = [int](Get-State).pid
        Send-Command 'tray-menu Salir'
        $deadline = (Get-Date).AddSeconds(20)
        while ((Get-Date) -lt $deadline -and (Get-Process -Id $appPid -ErrorAction SilentlyContinue)) { Start-Sleep -Milliseconds 250 }
        if (Get-Process -Id $appPid -ErrorAction SilentlyContinue) { throw 'el proceso sigue vivo 20 s después' }
        'proceso terminado'
    }
} finally {
    # Nada queda abierto: la app, el lanzador y el GitHub falso.
    $s = Get-State
    if ($s -and $s.pid) { Stop-Process -Id ([int]$s.pid) -Force -ErrorAction SilentlyContinue }
    foreach ($p in $launched) { if ($p -and -not $p.HasExited) { Stop-Process -Id $p.Id -Force -ErrorAction SilentlyContinue } }
    Stop-Job $server -ErrorAction SilentlyContinue; Remove-Job $server -Force -ErrorAction SilentlyContinue
    Remove-Item (Join-Path $env:TEMP 'convx-update\Convx-99.0.0.exe') -Force -ErrorAction SilentlyContinue
    Remove-Item Env:CONVX_DATA_DIR, Env:CONVX_SMOKE_DIR, Env:CONVX_UPDATE_API -ErrorAction SilentlyContinue
}

# ---------------------------------------------------------------- Informe
$log = if ($Target -eq 'dev') { Join-Path $kmp 'desktopHost\build-smoke\logs\convx.log' } else { Join-Path $DataDir 'convx.log' }
if (Test-Path $log) {
    Copy-Item $log (Join-Path $Work 'convx.log') -ErrorAction SilentlyContinue
    $problems = @(Select-String -Path $log -Pattern 'Exception|artwork failed' | Where-Object { $_.Line -notmatch '\[update\] check failed' })
    if ($problems.Count -gt 0) { Write-Host "Aviso: $($problems.Count) líneas con errores en el registro (ver convx.log)." -ForegroundColor Yellow }
}
$Results | Format-Table -AutoSize -Wrap | Out-String -Width 200 | Write-Host
$report = @("# Prueba de humo $Stamp ($Target)", '', '| Paso | Resultado | s | Detalle |', '| --- | --- | --- | --- |')
$report += $Results | ForEach-Object { "| $($_.Paso) | $($_.Resultado) | $($_.Segundos) | $($_.Detalle -replace '\|', '/') |" }
[IO.File]::WriteAllLines((Join-Path $Work 'informe.md'), [string[]]$report, $Utf8)

if ($Failed -eq 0) {
    Write-Host "Todo pasó ($($Results.Count) pasos)." -ForegroundColor Green
    if (-not $Keep) { Remove-Item $Work -Recurse -Force -ErrorAction SilentlyContinue } else { Write-Host "Capturas e informe: $Work" }
    exit 0
}
Write-Host "$Failed paso(s) fallaron. Capturas, registro e informe: $Work" -ForegroundColor Red
exit 1
