param(
    [Parameter(Mandatory)]
    [string]$ChromePath
)

$ErrorActionPreference = 'Stop'
$project = Split-Path $PSScriptRoot -Parent
$avatarSdk = Join-Path $project 'app/src/main/assets/voice_avatar/persona-avatar.js'
$drawables = Join-Path $project 'app/src/main/res/drawable-nodpi'
$temporary = Join-Path ([IO.Path]::GetTempPath()) ('dialo-sakura-export-' + [guid]::NewGuid())
New-Item -ItemType Directory $temporary | Out-Null

$layout = @"
<meta charset="utf-8">
<style>
html,body{margin:0;background:transparent}
#poses{display:grid;grid-template-columns:repeat(4,192px)}
.pose{width:192px;height:192px;overflow:hidden}
.art{width:100%;height:100%;transform:translateY(10.5%) scale(1.35)}
.prop .art{transform:none}
.pose:not(.body) [data-role=root] *{visibility:hidden}
.pose.head [data-role=head] *,.pose.eyes_open [data-role="eyes.open"] *,
.pose.eyes_closed [data-role="eyes.closed"] *{visibility:visible}
.head [data-role^="eyes."] *,.head [data-role^="brow."],.head [data-role^="blush."],
.head [data-role=mouth] *,.head [data-part=jawline],.eyes_open [data-role^="pupil."] *,
.body [data-role=head],.body [data-part=chinShadow]{visibility:hidden!important}
.eyes_closed [data-role="eyes.closed"]{display:block!important}
.prop [data-role="arm.right"]{opacity:1!important;transform:none!important}
.arm [data-role=root] [data-role="forearm.right"] > path,
.palm [data-role=root] [data-role="hand.open"] *,
.fist [data-role=root] [data-role="hand.fist"] *{visibility:visible!important}
.fist [data-role="hand.fist"]{display:block!important}
</style><div id="poses"></div>
"@
$scene = @"
<script>
for (const name of ["head","body","eyes_open","eyes_closed","arm","palm","fist"]) {
  const cell = document.createElement("div");
  const host = document.createElement("div");
  cell.className = "pose " + name + (["arm","palm","fist"].includes(name) ? " prop" : "");
  host.className = "art";
  cell.append(host);
  document.getElementById("poses").append(cell);
  PersonaAvatar.createAvatar({
    pack: PersonaAvatar.sakura, host, autoBlink: false, breathing: false,
    mouseTracking: false, reducedMotion: "always"
  });
}
</script>
"@

$source = Join-Path $temporary 'sakura-layers.html'
$sheetPath = Join-Path $temporary 'sakura-layers.png'
$profile = Join-Path $temporary 'profile'
$script = Get-Content -LiteralPath $avatarSdk -Raw
[IO.File]::WriteAllText($source, $layout + "<script>`n$script`n</script>" + $scene)
$sourceUrl = ([uri]$source).AbsoluteUri

$arguments = @(
    '--headless', '--disable-gpu', '--no-first-run', '--disable-background-networking',
    '--window-size=810,490', '--force-device-scale-factor=1', '--default-background-color=00000000',
    '--virtual-time-budget=1800', "--user-data-dir=`"$profile`"", "--screenshot=`"$sheetPath`"", $sourceUrl
)
Start-Process -FilePath $ChromePath -ArgumentList $arguments -WindowStyle Hidden -Wait
Add-Type -AssemblyName System.Drawing
$sheet = [Drawing.Bitmap]::new($sheetPath)
try {
    $roles = @('head', 'body', 'eyes_open', 'eyes_closed', 'arm', 'palm', 'fist')
    for ($index = 0; $index -lt $roles.Count; $index++) {
        $x = ($index % 4) * 192
        $y = [Math]::Floor($index / 4) * 192
        $bounds = [Drawing.Rectangle]::new($x, $y, 192, 192)
        $layer = $sheet.Clone($bounds, [Drawing.Imaging.PixelFormat]::Format32bppArgb)
        try {
            $visible = $false
            for ($py = 0; $py -lt $layer.Height -and !$visible; $py += 2) {
                for ($px = 0; $px -lt $layer.Width -and !$visible; $px += 2) {
                    $visible = $layer.GetPixel($px, $py).A -gt 0
                }
            }
            if (!$visible) { throw "Sakura layer '$($roles[$index])' rendered blank." }
            $file = Join-Path $temporary ('sakura_' + $roles[$index] + '.png')
            $layer.Save($file, [Drawing.Imaging.ImageFormat]::Png)
        } finally {
            $layer.Dispose()
        }
    }
} finally {
    $sheet.Dispose()
}

foreach ($role in $roles) {
    $name = 'sakura_' + $role + '.png'
    Copy-Item -LiteralPath (Join-Path $temporary $name) -Destination (Join-Path $drawables $name)
}
