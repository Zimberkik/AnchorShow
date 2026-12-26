$ErrorActionPreference = "Stop"
Add-Type -AssemblyName System.Drawing

# --- Crystal Show: генерация иконки мода 512x512 ---
$size = 512
$out  = "C:\ERA 3.6\AnchorShow\src\main\resources\assets\anchorshow\icon.png"

$bmp = New-Object System.Drawing.Bitmap($size, $size)
$g   = [System.Drawing.Graphics]::FromImage($bmp)
$g.SmoothingMode   = [System.Drawing.Drawing2D.SmoothingMode]::AntiAlias
$g.PixelOffsetMode = [System.Drawing.Drawing2D.PixelOffsetMode]::HighQuality

function Color([int]$r, [int]$gr, [int]$b, [int]$a = 255) {
    [System.Drawing.Color]::FromArgb($a, $r, $gr, $b)
}

function Pt([int]$x, [int]$y) {
    New-Object System.Drawing.Point($x, $y)
}

function FillPoly([System.Drawing.Point[]]$pts, [System.Drawing.Color]$color) {
    $b = New-Object System.Drawing.SolidBrush($color)
    $g.FillPolygon($b, $pts)
    $b.Dispose()
}

function Glow([int]$cx, [int]$cy, [int]$r0, [int]$step, [int]$count, [System.Drawing.Color]$base) {
    for ($i = $count; $i -ge 1; $i--) {
        $r = $r0 + $i * $step
        $a = [int]($base.A * (1.0 - $i / ($count + 1.0)))
        if ($a -le 0) { continue }
        $b = New-Object System.Drawing.SolidBrush((Color $base.R $base.G $base.B $a))
        $g.FillEllipse($b, ($cx - $r), ($cy - $r), (2 * $r), (2 * $r))
        $b.Dispose()
    }
}

# фон: тёмный сине-фиолетовый градиент
$rect = New-Object System.Drawing.Rectangle(0, 0, $size, $size)
$bg   = New-Object System.Drawing.Drawing2D.LinearGradientBrush($rect, (Color 30 16 48), (Color 5 3 10), 90.0)
$g.FillRectangle($bg, $rect)

# геометрия обсидианового куба (изометрия)
$cx    = 256
$cyTop = 330
$w     = 118
$hh    = 58
$side  = 108
$cyMid = $cyTop + $hh

# малиновое свечение кристалла
Glow 256 210 30 7 22 (Color 255 60 185 70)
Glow 256 250 20 5 10 (Color 255 130 215 85)

# грани куба
$topPts = @(
    (Pt $cx ($cyTop - $hh)),
    (Pt ($cx + $w) $cyTop),
    (Pt $cx $cyMid),
    (Pt ($cx - $w) $cyTop)
)
$leftPts = @(
    (Pt ($cx - $w) $cyTop),
    (Pt $cx $cyMid),
    (Pt $cx ($cyMid + $side)),
    (Pt ($cx - $w) ($cyTop + $side))
)
$rightPts = @(
    (Pt ($cx + $w) $cyTop),
    (Pt $cx $cyMid),
    (Pt $cx ($cyMid + $side)),
    (Pt ($cx + $w) ($cyTop + $side))
)

FillPoly $leftPts  (Color 34 20 52)
FillPoly $rightPts (Color 20 11 32)
FillPoly $topPts   (Color 52 30 78)

# рёбра обсидиана
$edgePen = New-Object System.Drawing.Pen((Color 150 110 190 95), 3)
$g.DrawPolygon($edgePen, $topPts)
$g.DrawLine($edgePen, $cx, $cyMid, $cx, ($cyMid + $side))
$g.DrawLine($edgePen, ($cx - $w), $cyTop, ($cx - $w), ($cyTop + $side))
$g.DrawLine($edgePen, ($cx + $w), $cyTop, ($cx + $w), ($cyTop + $side))
$edgePen.Dispose()

# эндер-кристалл: две половинки + белое ядро
$cTop = 96
$cBot = 252
$cw   = 36

$crystalLeft = @(
    (Pt $cx $cTop),
    (Pt ($cx - $cw) ($cTop + 62)),
    (Pt ($cx - $cw) ($cTop + 104)),
    (Pt $cx $cBot),
    (Pt $cx ($cTop + 62))
)
$crystalRight = @(
    (Pt $cx $cTop),
    (Pt ($cx + $cw) ($cTop + 62)),
    (Pt ($cx + $cw) ($cTop + 104)),
    (Pt $cx $cBot),
    (Pt $cx ($cTop + 62))
)
FillPoly $crystalLeft  (Color 250 105 195)
FillPoly $crystalRight (Color 170 45 140)

# белые блики по граням
$shine = @(
    (Pt $cx $cTop),
    (Pt ($cx - 16) ($cTop + 60)),
    (Pt $cx ($cTop + 60))
)
FillPoly $shine (Color 255 225 245 110)

# ядро
$core = @(
    (Pt $cx ($cTop + 62)),
    (Pt ($cx + 14) ($cTop + 92)),
    (Pt $cx ($cTop + 122)),
    (Pt ($cx - 14) ($cTop + 92))
)
FillPoly $core (Color 255 250 255)
$coreIn = @(
    (Pt $cx ($cTop + 74)),
    (Pt ($cx + 8) ($cTop + 92)),
    (Pt $cx ($cTop + 110)),
    (Pt ($cx - 8) ($cTop + 92))
)
FillPoly $coreIn (Color 255 120 220)

# контур кристалла
$cPen = New-Object System.Drawing.Pen((Color 255 240 250 200), 2)
$g.DrawPolygon($cPen, @(
    (Pt $cx $cTop),
    (Pt ($cx + $cw) ($cTop + 62)),
    (Pt ($cx + $cw) ($cTop + 104)),
    (Pt $cx $cBot),
    (Pt ($cx - $cw) ($cTop + 104)),
    (Pt ($cx - $cw) ($cTop + 62))
))
$g.DrawLine($cPen, $cx, $cTop, $cx, $cBot)
$cPen.Dispose()

# искры вокруг
foreach ($p in @(@(120, 150, 10), @(392, 190, 13), @(150, 300, 8), @(370, 330, 9))) {
    $x = $p[0]; $y = $p[1]; $s = $p[2]
    $spark = @(
        (Pt $x ($y - $s)),
        (Pt ($x + $s) $y),
        (Pt $x ($y + $s)),
        (Pt ($x - $s) $y)
    )
    FillPoly $spark (Color 255 200 240 210)
}

# виньетка
$vig = New-Object System.Drawing.Drawing2D.GraphicsPath
$vig.AddEllipse(-90, -90, ($size + 180), ($size + 180))
$vigBrush = New-Object System.Drawing.Drawing2D.PathGradientBrush($vig)
$vigBrush.CenterColor = (Color 0 0 0 0)
$vigBrush.SurroundColors = @((Color 0 0 0 210))
$g.FillRectangle($vigBrush, $rect)
$vigBrush.Dispose()
$vig.Dispose()

$g.Dispose()
$bmp.Save($out, [System.Drawing.Imaging.ImageFormat]::Png)
$bmp.Dispose()

"ICON: $out  ($([math]::Round((Get-Item $out).Length / 1KB, 1)) KB)"
