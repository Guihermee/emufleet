<#
  Generates the EmuFleet icon (the same "three phones" logo used in the app's top bar):
    app/src/main/resources/icon.png   window and taskbar icon (256 px)
    app/icons/emufleet.ico            installer and shortcut icon (16..256 px)

  Run from the repository root:  powershell -ExecutionPolicy Bypass -File tools/make-icon.ps1
#>
Add-Type -AssemblyName System.Drawing
$root = Split-Path -Parent $PSScriptRoot

function New-Logo([int]$size) {
    $bmp = New-Object System.Drawing.Bitmap $size, $size
    $g = [System.Drawing.Graphics]::FromImage($bmp)
    $g.SmoothingMode = [System.Drawing.Drawing2D.SmoothingMode]::AntiAlias
    $g.Clear([System.Drawing.Color]::Transparent)

    # Rounded square background (same proportions as the 40 dp logo, radius 10 dp).
    $r = $size * 10 / 40
    $path = New-Object System.Drawing.Drawing2D.GraphicsPath
    $path.AddArc(0, 0, 2 * $r, 2 * $r, 180, 90)
    $path.AddArc($size - 2 * $r, 0, 2 * $r, 2 * $r, 270, 90)
    $path.AddArc($size - 2 * $r, $size - 2 * $r, 2 * $r, 2 * $r, 0, 90)
    $path.AddArc(0, $size - 2 * $r, 2 * $r, 2 * $r, 90, 90)
    $path.CloseFigure()
    $g.FillPath((New-Object System.Drawing.SolidBrush ([System.Drawing.Color]::FromArgb(255, 0x1E, 0x5C, 0x45))), $path)

    # Three "phones": 7 dp wide, 3 dp apart, heights 14/20/14 dp, bottom-aligned and centered.
    $unit = $size / 40
    $w = 7 * $unit; $gap = 3 * $unit
    $heights = @(14, 20, 14)
    $left = ($size - (3 * $w + 2 * $gap)) / 2
    $bottom = ($size + 20 * $unit) / 2
    $brush = New-Object System.Drawing.SolidBrush ([System.Drawing.Color]::FromArgb(255, 0x3D, 0xDC, 0x97))
    for ($i = 0; $i -lt 3; $i++) {
        $h = $heights[$i] * $unit
        $x = $left + $i * ($w + $gap)
        $bar = New-Object System.Drawing.Drawing2D.GraphicsPath
        $br = [Math]::Max(1, 2 * $unit)
        $bar.AddArc($x, $bottom - $h, 2 * $br, 2 * $br, 180, 90)
        $bar.AddArc($x + $w - 2 * $br, $bottom - $h, 2 * $br, 2 * $br, 270, 90)
        $bar.AddArc($x + $w - 2 * $br, $bottom - 2 * $br, 2 * $br, 2 * $br, 0, 90)
        $bar.AddArc($x, $bottom - 2 * $br, 2 * $br, 2 * $br, 90, 90)
        $bar.CloseFigure()
        $g.FillPath($brush, $bar)
    }
    $g.Dispose()
    return $bmp
}

function Get-PngBytes($bmp) {
    $ms = New-Object System.IO.MemoryStream
    $bmp.Save($ms, [System.Drawing.Imaging.ImageFormat]::Png)
    return $ms.ToArray()
}

# PNG for the window icon.
$resDir = Join-Path $root "app/src/main/resources"
New-Item -ItemType Directory -Force $resDir | Out-Null
(New-Logo 256).Save((Join-Path $resDir "icon.png"), [System.Drawing.Imaging.ImageFormat]::Png)

# ICO with PNG-compressed images (supported since Windows Vista).
$sizes = @(16, 24, 32, 48, 64, 128, 256)
$images = New-Object 'System.Collections.Generic.List[byte[]]'
foreach ($s in $sizes) { $images.Add([byte[]](Get-PngBytes (New-Logo $s))) }
$icoDir = Join-Path $root "app/icons"
New-Item -ItemType Directory -Force $icoDir | Out-Null
$out = New-Object System.IO.BinaryWriter ([System.IO.File]::Create((Join-Path $icoDir "emufleet.ico")))
$out.Write([UInt16]0); $out.Write([UInt16]1); $out.Write([UInt16]$sizes.Count)
$offset = 6 + 16 * $sizes.Count
for ($i = 0; $i -lt $sizes.Count; $i++) {
    $s = $sizes[$i]; $data = $images[$i]
    $out.Write([byte]($(if ($s -ge 256) { 0 } else { $s })))
    $out.Write([byte]($(if ($s -ge 256) { 0 } else { $s })))
    $out.Write([byte]0); $out.Write([byte]0)
    $out.Write([UInt16]1); $out.Write([UInt16]32)
    $out.Write([UInt32]$data.Length); $out.Write([UInt32]$offset)
    $offset += $data.Length
}
foreach ($data in $images) { $out.Write($data) }
$out.Close()
"Icons written to app/src/main/resources/icon.png and app/icons/emufleet.ico"
