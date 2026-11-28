<#
.SYNOPSIS
Writes a Markdown report from one or more Measure.ps1 result files. Runs from all files are combined.

.EXAMPLE
./Report.ps1 -Json a.json, b.json -Label baseline-0.1.0-beta.3 -OutPath ../../local/perf/baseline-0.1.0-beta.3.md
#>
param(
    [Parameter(Mandatory)][string[]]$Json,
    [Parameter(Mandatory)][string]$Label,
    [Parameter(Mandatory)][string]$OutPath
)

$ErrorActionPreference = 'Stop'
$files = @($Json | ForEach-Object { Get-Content -Raw -Encoding utf8 $_ | ConvertFrom-Json })
$all = @($files | ForEach-Object { $_.runs })
$device = $files[0].device
$builds = @($files | ForEach-Object { "$($_.build.versionName) ($($_.build.versionCode))" } | Select-Object -Unique)
if ($builds.Count -gt 1) { throw "The files are from different builds: $($builds -join ', ')" }
$build = $files[0].build
$dates = @($files | ForEach-Object { ([datetime]$_.date).ToString('yyyy-MM-dd') } | Select-Object -Unique)

function Get-Median($Values) {
    $v = @($Values | Where-Object { $null -ne $_ } | ForEach-Object { [double]$_ } | Sort-Object)
    if ($v.Count -eq 0) { return $null }
    if ($v.Count % 2) { $v[[int][math]::Floor($v.Count / 2)] } else { ($v[$v.Count / 2 - 1] + $v[$v.Count / 2]) / 2 }
}
function Format-Mb($Kb) { if ($null -eq $Kb) { '—' } else { '{0:N1}' -f ($Kb / 1024) } }

$md = @()
$md += "# $Label"
$md += ''
$md += "$($device.model), Android API $($device.sdk), $([math]::Round($device.memTotalKb / 1MB, 1)) GB RAM, $($device.screen), animation scale $($device.animationScale). Build $($builds[0])$(if ($build.debuggable) { ', DEBUGGABLE' }). $($all.Count) runs, $($dates -join ' and ')."
$md += ''
$md += 'Medians across runs; each run''s value in brackets. Made by `tools/perf/Measure.ps1`.'
$md += ''
$md += '## Memory (MB)'
$md += ''
$md += '| When | Total PSS | Graphics | Native heap | Java heap | Device DMA-BUF |'
$md += '|---|---|---|---|---|---|'
foreach ($phase in @(
        @('memoryFresh', 'Fresh start'),
        @('memoryAfterGrid', 'After grid scrolling'),
        @('memoryAfterWallpapers', 'After wallpaper switches'),
        @('memoryAfterIconPacks', 'After icon pack switches'),
        @('memoryBackground', 'In background (30 s)'))) {
    $name = $phase[0]
    $cells = foreach ($f in 'totalPssKb', 'graphicsKb', 'nativeHeapKb', 'javaHeapKb', 'systemDmabufKb') {
        $vals = @($all | ForEach-Object { $_.$name.$f })
        "$(Format-Mb (Get-Median $vals)) [$((($vals | ForEach-Object { Format-Mb $_ }) -join ', '))]"
    }
    $gone = @($all | Where-Object { -not $_.$name.alive }).Count
    $md += "| $($phase[1])$(if ($gone) { " ($gone runs: process gone)" }) | $($cells -join ' | ') |"
}
$md += ''
$md += 'Device DMA-BUF is the whole device''s GPU buffer memory, where GPU-only bitmaps live; PSS leaves it out. Older result files don''t have it (—).'
$md += ''
$md += "Wallpaper switches per run: $($all[0].wallpaper.switches). Icon pack switches per run: $($all[0].iconPack.switches). Memory accumulates through a run (the phases run in the order above)."
$md += ''
$md += '## Frames (dock + grid scenario)'
$md += ''
$md += '| Metric | Median | Runs |'
$md += '|---|---|---|'
foreach ($f in 'frames', 'jankyPercent', 'p50Ms', 'p90Ms', 'p95Ms', 'p99Ms', 'gpuP50Ms', 'slowUiThread', 'slowBitmapUploads') {
    $vals = @($all | ForEach-Object { $_.frames.$f })
    $md += "| $f | $(Get-Median $vals) | $($vals -join ', ') |"
}
$md += ''
$md += '## Start-up (ms)'
$md += ''
$md += '| Measure | Median | All |'
$md += '|---|---|---|'
$cold = @($all | ForEach-Object { $_.coldStarts | ForEach-Object { $_.totalMs } })
$homeTimes = @($all | ForEach-Object { $_.homePresses | ForEach-Object { $_.totalMs } })
$homeStates = (@($all | ForEach-Object { $_.homePresses | ForEach-Object { $_.state } }) | Group-Object | ForEach-Object { "$($_.Name) x$($_.Count)" }) -join ', '
$md += "| Cold start (am start -W TotalTime) | $(Get-Median $cold) | $($cold -join ', ') |"
$md += "| Home press from another app ($homeStates) | $(Get-Median $homeTimes) | $($homeTimes -join ', ') |"

New-Item -ItemType Directory -Force (Split-Path $OutPath) | Out-Null
$md | Out-File -Encoding utf8 $OutPath
Write-Host "Wrote $OutPath"
