# Run from desktop after cargo build --locked --release -p cairn
# Stages an unsigned preview only. No registration, certificate creation or installation.
$ErrorActionPreference="Stop"
$makeappx=Get-ChildItem 'C:\Program Files (x86)\Windows Kits\10\bin\*\x64\makeappx.exe' |
  Sort-Object FullName -Descending | Select-Object -First 1
if (!$makeappx){ throw "Install the Windows SDK packaging tools" }
$root=Join-Path $PSScriptRoot "..\target"
$stage=Join-Path $root ("msix-"+[guid]::NewGuid())
New-Item -ItemType Directory -Path "$stage\Assets" -Force | Out-Null
Copy-Item -LiteralPath "$PSScriptRoot\AppxManifest.xml" -Destination $stage
Copy-Item -LiteralPath "$root\release\cairn.exe" -Destination $stage
Add-Type -AssemblyName System.Drawing
foreach ($logo in @(@("App",44),@("Store",50),@("Tile",150))) {
  $size=[int]$logo[1]
  $bitmap=[System.Drawing.Bitmap]::new($size,$size)
  $g=[System.Drawing.Graphics]::FromImage($bitmap)
  $g.SmoothingMode="AntiAlias"
  $g.Clear([System.Drawing.ColorTranslator]::FromHtml("#245C43"))
  $g.ScaleTransform($size/108.0,$size/108.0)
  $pen=[System.Drawing.Pen]::new([System.Drawing.ColorTranslator]::FromHtml("#F5F3EC"),14)
  $pen.StartCap=[System.Drawing.Drawing2D.LineCap]::Round
  $pen.EndCap=$pen.StartCap
  $g.DrawLine($pen,37,68,71,68)
  $g.DrawLine($pen,44,49,65,49)
  $g.DrawLine($pen,52,30,57,30)
  $bitmap.Save("$stage\Assets\$($logo[0]).png",[System.Drawing.Imaging.ImageFormat]::Png)
  $pen.Dispose()
  $g.Dispose()
  $bitmap.Dispose()
}
& $makeappx.FullName pack /d $stage /p "$root\Cairn-UNSIGNED.msix" /o
if($LASTEXITCODE){throw "MSIX validation failed"}
