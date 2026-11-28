# Helpers for driving MonLauncher on a TV or emulator over adb, safely.
# Every OK press goes through Select-Focused, which checks the focused item first.

$script:Serial = $null

function Set-TvSerial([string]$Serial) { $script:Serial = $Serial }

function Invoke-Adb {
    $a = @()
    if ($script:Serial) { $a += @('-s', $script:Serial) }
    & adb @a @args
}

function Invoke-TvShell([string]$Command) { Invoke-Adb shell $Command }

# Reads the screen's accessibility tree. Returns the parsed XML.
function Get-TvUi {
    for ($i = 0; $i -lt 3; $i++) {
        $xml = Invoke-TvShell 'uiautomator dump /data/local/tmp/mon-perf-ui.xml >/dev/null && cat /data/local/tmp/mon-perf-ui.xml && rm /data/local/tmp/mon-perf-ui.xml'
        $text = ($xml -join "`n")
        $start = $text.IndexOf('<?xml')
        if ($start -ge 0) { return [xml]$text.Substring($start) }
        Start-Sleep -Milliseconds 500
    }
    throw 'Could not read the screen (uiautomator dump failed).'
}

# Every text and content-desc inside a node, including the node itself.
function Get-NodeLabels($Node) {
    $labels = @()
    foreach ($n in @($Node) + @($Node.SelectNodes('.//node'))) {
        if ($n.text) { $labels += $n.text }
        if ($n.'content-desc') { $labels += $n.'content-desc' }
    }
    $labels
}

# The focused item's labels, or an empty list if nothing is focused.
function Get-FocusedLabels($Ui = (Get-TvUi)) {
    $node = $Ui.SelectSingleNode("//node[@focused='true']")
    if (-not $node) { return }
    Get-NodeLabels $node   # callers wrap in @() when they need a list
}

function Test-ScreenHas([string]$Label, $Ui = (Get-TvUi)) {
    [bool]$Ui.SelectSingleNode("//node[@text='$Label' or @content-desc='$Label']")
}

function Get-TopActivity {
    # Android 12+ calls it topResumedActivity, Android 11 mResumedActivity.
    # No grep -m1: stopping early makes dumpsys print a broken-pipe error.
    $line = @(Invoke-TvShell 'dumpsys activity activities | grep -E ResumedActivity[:=]')[0]
    if ("$line" -match 'u0 (\S+)') { $Matches[1] } else { '' }
}

$script:KeyCodes = @{ Up = 19; Down = 20; Left = 21; Right = 22; Ok = 23; Back = 4; Home = 3 }

# Presses a key. OK is refused here; use Select-Focused.
function Send-TvKey([ValidateSet('Up', 'Down', 'Left', 'Right', 'Back', 'Home')][string]$Key, [int]$Times = 1, [int]$DelayMs = 350) {
    for ($i = 0; $i -lt $Times; $i++) {
        Invoke-TvShell "input keyevent $($script:KeyCodes[$Key])" | Out-Null
        Start-Sleep -Milliseconds $DelayMs
    }
}

# True if the screen read shows MonLauncher's item with this label focused.
function Test-LauncherFocus($Ui, [string]$Label) {
    $node = $Ui.SelectSingleNode("//node[@focused='true']")
    $node -and $node.package -eq 'mon.launcher' -and @(Get-NodeLabels $node) -contains $Label
}

# Presses OK only if a fresh screen read shows MonLauncher in front with the expected item focused.
function Select-Focused([string]$Expect, [int]$WaitMs = 800) {
    $ui = Get-TvUi
    if (-not (Test-LauncherFocus $ui $Expect)) {
        throw "Refusing OK: expected '$Expect' focused in MonLauncher, found '$((Get-FocusedLabels $ui) -join ' | ')'."
    }
    Invoke-TvShell "input keyevent $($script:KeyCodes['Ok'])" | Out-Null
    Start-Sleep -Milliseconds $WaitMs
}

# Moves to an item and presses OK on it.
# Arrow keys can't open anything, so the expected number of presses ($Steps) goes without reading the screen.
# Then one screen read right before OK checks the focused item. If it's not the expected one, it falls back
# to one press and one read at a time. Screen reads take about 2.5 s on a TV, so this is what keeps it fast.
function Select-Item([string]$Label, [ValidateSet('Up', 'Down', 'Left', 'Right')][string]$Direction, [int]$Steps = 0, [int]$MaxExtra = 12, [int]$WaitMs = 800) {
    if ($Steps -gt 0) { Send-TvKey $Direction -Times $Steps -DelayMs 250 }
    for ($i = 0; $i -le $MaxExtra; $i++) {
        $ui = Get-TvUi
        if (Test-LauncherFocus $ui $Label) {
            Invoke-TvShell "input keyevent $($script:KeyCodes['Ok'])" | Out-Null
            Start-Sleep -Milliseconds $WaitMs
            return
        }
        if ($i -lt $MaxExtra) { Send-TvKey $Direction }
    }
    throw "Couldn't reach '$Label' by pressing $Direction (focused: '$((Get-FocusedLabels $ui) -join ' | ')')."
}

# Waits until a label shows on screen.
function Wait-ScreenHas([string]$Label, [int]$TimeoutSec = 10) {
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    while ((Get-Date) -lt $deadline) {
        if (Test-ScreenHas $Label) { return }
        Start-Sleep -Milliseconds 400
    }
    throw "Timed out waiting for '$Label' on screen."
}

Export-ModuleMember -Function *
