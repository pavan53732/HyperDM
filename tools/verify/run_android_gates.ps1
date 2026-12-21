#Requires -Version 5.1
<#
.SYNOPSIS
    HyperDM Android gate runner (Windows PowerShell).

.DESCRIPTION
    Runs the Android gates for one device in strict sequence:
      1 :app:compileDebugKotlin
      2 :browser:testDebugUnitTest :app:testDebugUnitTest
      3 :app:assembleDebug
      4 :app:connectedAndroidTest   (skipped without the gate-E parity docs)
      5 optional screenshot capture
      6 placeholder audit over added diff lines
      7 git status --porcelain vs an optional baseline

    Every Gradle invocation passes --offline. Commands never run in parallel:
    one Gradle or adb operation at a time. The script never runs git write
    commands (no add, commit, push, reset, checkout, clean or stash).

.PARAMETER DeviceSerial
    Target serial. Defaults to $env:HYPERDM_DEVICE_SERIAL, else emulator-5554.
    Must appear in -AllowedSerials (or $env:HYPERDM_ALLOWED_SERIALS).

.PARAMETER AllowedSerials
    Comma-separated allowlist of serials this script may touch. Defaults to
    $env:HYPERDM_ALLOWED_SERIALS, else emulator-5554 only. Set the environment
    variables locally to include a physical device; keep them out of commits.

.PARAMETER SkipConnected
    Skip :app:connectedAndroidTest even when the parity docs allow it.

.PARAMETER BaselinePath
    Optional file with a previous `git status --porcelain` snapshot. Added
    and removed working-tree entries are printed.

.PARAMETER CaptureScreenshot
    Optional screenshot name. Saves captures/hyperdm/<n>_<name>.png where <n>
    starts at 80 and increments from the highest existing capture number.

.PARAMETER StrictPlaceholders
    Fail (instead of only reporting) when added diff lines contain
    placeholder markers such as TODO or "coming soon".

.PARAMETER StrictTree
    Fail when the working tree differs from -BaselinePath. Requires
    -BaselinePath.

.EXAMPLE
    .\tools\verify\run_android_gates.ps1

.EXAMPLE
    .\tools\verify\run_android_gates.ps1 -DeviceSerial emulator-5554 -SkipConnected

.EXAMPLE
    .\tools\verify\run_android_gates.ps1 -BaselinePath baseline.txt -StrictTree

.EXAMPLE
    .\tools\verify\run_android_gates.ps1 -SkipConnected -CaptureScreenshot my-shot
#>
[CmdletBinding()]
param(
    [string]$DeviceSerial = $(if ($env:HYPERDM_DEVICE_SERIAL) { $env:HYPERDM_DEVICE_SERIAL } else { 'emulator-5554' }),
    [string]$AllowedSerials = $(if ($env:HYPERDM_ALLOWED_SERIALS) { $env:HYPERDM_ALLOWED_SERIALS } else { 'emulator-5554' }),
    [switch]$SkipConnected,
    [string]$BaselinePath,
    [string]$CaptureScreenshot,
    [switch]$StrictPlaceholders,
    [switch]$StrictTree
)

# --------------------------------------------------------------- guards
# Refuse any target outside the locally configured allowlist.
$AllowedDevices = @($AllowedSerials -split '[,; ]+' | Where-Object { $_ })
if ($AllowedDevices -notcontains $DeviceSerial) {
    Write-Host ("REFUSED: device '{0}' is not in the allowlist. Set HYPERDM_ALLOWED_SERIALS locally or pass -AllowedSerials (allowed: {1})." -f $DeviceSerial, ($AllowedDevices -join ', ')) -ForegroundColor Red
    exit 2
}

$ScriptDir = $PSScriptRoot
if (-not $ScriptDir) { $ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path }
$RepoRoot = Split-Path -Parent (Split-Path -Parent $ScriptDir)
Set-Location -LiteralPath $RepoRoot

if ($BaselinePath -and -not (Test-Path -LiteralPath $BaselinePath)) {
    Write-Host ("ERROR: baseline file not found: {0}" -f $BaselinePath) -ForegroundColor Red
    exit 2
}
if ($StrictTree -and -not $BaselinePath) {
    Write-Host 'ERROR: -StrictTree requires -BaselinePath.' -ForegroundColor Red
    exit 2
}

# --------------------------------------------------------------- environment
$JdkHome = $env:JAVA_HOME
if (-not $JdkHome -or -not (Test-Path -LiteralPath $JdkHome)) {
    Write-Host 'ERROR: JAVA_HOME is not set to a valid JDK 21 (the Gradle wrapper build needs JDK 21).' -ForegroundColor Red
    exit 2
}
$env:PATH = (Join-Path $JdkHome 'bin') + ';' + $env:PATH

$SdkRoot = $env:ANDROID_HOME
if (-not $SdkRoot) { $SdkRoot = Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
if (Test-Path -LiteralPath $SdkRoot) {
    if (-not $env:ANDROID_HOME) { $env:ANDROID_HOME = $SdkRoot }
    if (-not $env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT = $SdkRoot }
}

$Gradle = Join-Path $RepoRoot 'gradlew.bat'
if (-not (Test-Path -LiteralPath $Gradle)) {
    Write-Host ("ERROR: gradlew.bat not found at {0}" -f $Gradle) -ForegroundColor Red
    exit 2
}

# --------------------------------------------------------------- logging
$Timestamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$LogDir = Join-Path $RepoRoot ('tools\verify\logs\' + $Timestamp)
New-Item -ItemType Directory -Force -Path $LogDir | Out-Null

$Results = New-Object System.Collections.Generic.List[object]

function Add-Result {
    param([string]$Step, [string]$Status, [string]$Detail)
    $Results.Add([pscustomobject]@{ Step = $Step; Status = $Status; Detail = $Detail })
}

function Write-Summary {
    Write-Host ''
    Write-Host '==================== ANDROID GATE SUMMARY ===================='
    Write-Host ('{0,-6} {1,-30} {2}' -f 'STATUS', 'STEP', 'DETAIL')
    foreach ($result in $Results) {
        Write-Host ('{0,-6} {1,-30} {2}' -f $result.Status, $result.Step, $result.Detail)
    }
    Write-Host '=============================================================='
    $failed = @($Results | Where-Object { $_.Status -eq 'FAIL' })
    if ($failed.Count -gt 0) {
        Write-Host ("RESULT: FAIL ({0} check(s) failed)" -f $failed.Count) -ForegroundColor Red
        exit 1
    }
    Write-Host 'RESULT: PASS' -ForegroundColor Green
    exit 0
}

function Resolve-Adb {
    if ($env:ANDROID_HOME) {
        $candidate = Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe'
        if (Test-Path -LiteralPath $candidate) { return $candidate }
    }
    $command = Get-Command adb -ErrorAction SilentlyContinue
    if ($command) { return $command.Source }
    return $null
}

function Get-DeviceState {
    param([string]$AdbPath)
    # The first adb call may print daemon-startup lines on stderr; the state
    # is the last non-empty line of the combined output.
    $raw = (& $AdbPath -s $DeviceSerial get-state 2>&1 | Out-String)
    $lines = @($raw -split "`r?`n" | ForEach-Object { $_.Trim() } | Where-Object { $_ -ne '' })
    if ($lines.Count -eq 0) { return '' }
    return $lines[-1]
}

function Invoke-Native {
    param(
        [string]$Step,
        [string]$LogName,
        [string]$FilePath,
        [string[]]$Arguments = @(),
        [switch]$StopOnFailure
    )
    $logPath = Join-Path $LogDir $LogName
    Write-Host ''
    Write-Host ('== {0} ==' -f $Step) -ForegroundColor Cyan
    Write-Host ('> {0} {1}' -f $FilePath, ($Arguments -join ' '))
    & $FilePath @Arguments 2>&1 | Tee-Object -FilePath $logPath
    $exitCode = $LASTEXITCODE
    if ($exitCode -eq 0) {
        Add-Result -Step $Step -Status 'PASS' -Detail ('log: {0}' -f $logPath)
        return
    }
    Add-Result -Step $Step -Status 'FAIL' -Detail ('exit {0} (log: {1})' -f $exitCode, $logPath)
    if ($StopOnFailure) { Write-Summary }
}

function Invoke-GradleStep {
    param([string]$Step, [string]$LogName, [string[]]$Tasks)
    # --offline is mandatory: this runner never downloads dependencies.
    $gradleArguments = @($Tasks) + @('--offline', '--console=plain')
    Invoke-Native -Step $Step -LogName $LogName -FilePath $Gradle -Arguments $gradleArguments -StopOnFailure
}

# --------------------------------------------------------------- header
Write-Host 'HyperDM Android gate runner' -ForegroundColor Cyan
Write-Host ('repo:   {0}' -f $RepoRoot)
Write-Host ('device: {0} (allowed)' -f $DeviceSerial)
Write-Host ('java:   {0}' -f $env:JAVA_HOME)
Write-Host ('logs:   {0}' -f $LogDir)
Write-Host 'mode:   strictly sequential, one Gradle/ADB operation at a time'
Write-Host 'gradle: --offline always'

# --------------------------------------------------------------- 1-3 build gates
Invoke-GradleStep -Step '1 compileDebugKotlin' -LogName '1-compileDebugKotlin.log' -Tasks @(':app:compileDebugKotlin')
Invoke-GradleStep -Step '2 unit tests (browser, app)' -LogName '2-unit-tests.log' -Tasks @(':browser:testDebugUnitTest', ':app:testDebugUnitTest')
Invoke-GradleStep -Step '3 assembleDebug' -LogName '3-assembleDebug.log' -Tasks @(':app:assembleDebug')

# --------------------------------------------------------------- 4 connected tests
$connectedSkipReason = $null
if ($SkipConnected) {
    $connectedSkipReason = 'requested with -SkipConnected'
} else {
    # Gate-E precondition: both parity docs must exist and say COMPLETE.
    $parityDocs = @('docs\1DM_FEATURE_PARITY.md', 'docs\1DM_DEPTH_PARITY.md')
    $parityProblems = @()
    foreach ($doc in $parityDocs) {
        $docPath = Join-Path $RepoRoot $doc
        $display = $doc -replace '\\', '/'
        if (-not (Test-Path -LiteralPath $docPath)) {
            $parityProblems += ('{0} missing' -f $display)
        } elseif (-not (Select-String -LiteralPath $docPath -Pattern 'COMPLETE' -Quiet)) {
            $parityProblems += ('{0} has no COMPLETE marker' -f $display)
        }
    }
    if ($parityProblems.Count -gt 0) {
        $connectedSkipReason = 'gate-E precondition not met: ' + ($parityProblems -join '; ')
    }
}
if ($connectedSkipReason) {
    Write-Host ''
    Write-Host '== 4 connectedAndroidTest ==' -ForegroundColor Cyan
    Write-Host ('SKIPPED: {0}' -f $connectedSkipReason) -ForegroundColor Yellow
    Add-Result -Step '4 connectedAndroidTest' -Status 'SKIP' -Detail $connectedSkipReason
} else {
    $adb = Resolve-Adb
    if (-not $adb) {
        Add-Result -Step '4 connectedAndroidTest' -Status 'FAIL' -Detail 'adb not found (set ANDROID_HOME or install platform-tools)'
        Write-Summary
    }
    $deviceState = Get-DeviceState -AdbPath $adb
    ('adb -s {0} get-state => {1}' -f $DeviceSerial, $deviceState) | Set-Content -LiteralPath (Join-Path $LogDir '4-device-state.log')
    if ($deviceState -ne 'device') {
        Add-Result -Step '4 connectedAndroidTest' -Status 'FAIL' -Detail ("device {0} not attached (state: '{1}')" -f $DeviceSerial, $deviceState)
        Write-Summary
    }
    $env:ANDROID_SERIAL = $DeviceSerial
    Invoke-GradleStep -Step '4 connectedAndroidTest' -LogName '4-connectedAndroidTest.log' -Tasks @(':app:connectedAndroidTest', ('-Pandroid.injected.device.serial=' + $DeviceSerial))
}

# --------------------------------------------------------------- 5 screenshot
if ($CaptureScreenshot) {
    Write-Host ''
    Write-Host '== 5 screenshot capture ==' -ForegroundColor Cyan
    $captureLog = Join-Path $LogDir '5-screenshot.log'
    $adb = Resolve-Adb
    $captureLines = New-Object System.Collections.Generic.List[string]
    if (-not $adb) {
        $captureLines.Add('adb not found (set ANDROID_HOME or install platform-tools)')
        Add-Result -Step '5 screenshot capture' -Status 'FAIL' -Detail 'adb not found'
    } else {
        $deviceState = Get-DeviceState -AdbPath $adb
        $captureLines.Add(('adb -s {0} get-state => {1}' -f $DeviceSerial, $deviceState))
        if ($deviceState -ne 'device') {
            Add-Result -Step '5 screenshot capture' -Status 'FAIL' -Detail ("device {0} not attached (state: '{1}')" -f $DeviceSerial, $deviceState)
        } else {
            $captureDir = Join-Path $RepoRoot 'captures\hyperdm'
            New-Item -ItemType Directory -Force -Path $captureDir | Out-Null
            # Numbering starts at 80 and follows the highest existing capture.
            $highest = 79
            Get-ChildItem -LiteralPath $captureDir -File | ForEach-Object {
                if ($_.Name -match '^(\d+)[_-]') {
                    $number = [int]$Matches[1]
                    if ($number -gt $highest) { $highest = $number }
                }
            }
            $next = $highest + 1
            $safeName = ($CaptureScreenshot -replace '[^A-Za-z0-9_.-]', '-').Trim('-')
            if (-not $safeName) { $safeName = 'capture' }
            $fileName = '{0:D2}_{1}.png' -f $next, $safeName
            $outPath = Join-Path $captureDir $fileName

            $processInfo = New-Object System.Diagnostics.ProcessStartInfo
            $processInfo.FileName = $adb
            $processInfo.Arguments = ('-s {0} exec-out screencap -p' -f $DeviceSerial)
            $processInfo.RedirectStandardOutput = $true
            $processInfo.RedirectStandardError = $true
            $processInfo.UseShellExecute = $false
            $processInfo.CreateNoWindow = $true
            $process = [System.Diagnostics.Process]::Start($processInfo)
            $stderrTask = $process.StandardError.ReadToEndAsync()
            $outStream = [System.IO.File]::Create($outPath)
            try { $process.StandardOutput.BaseStream.CopyTo($outStream) } finally { $outStream.Dispose() }
            $stderrText = $stderrTask.Result
            $process.WaitForExit()
            $exitCode = $process.ExitCode
            $size = (Get-Item -LiteralPath $outPath).Length

            # exec-out should be binary-safe; verify the PNG signature anyway.
            $pngOk = $false
            if ($size -ge 8) {
                $stream = [System.IO.File]::OpenRead($outPath)
                $header = New-Object byte[] 8
                try { $null = $stream.Read($header, 0, 8) } finally { $stream.Dispose() }
                $pngOk = ($header[0] -eq 0x89) -and ($header[1] -eq 0x50) -and ($header[2] -eq 0x4E) -and ($header[3] -eq 0x47) -and
                         ($header[4] -eq 0x0D) -and ($header[5] -eq 0x0A) -and ($header[6] -eq 0x1A) -and ($header[7] -eq 0x0A)
            }

            $captureLines.Add(('command: {0} {1}' -f $adb, $processInfo.Arguments))
            $captureLines.Add(('exit: {0}' -f $exitCode))
            $captureLines.Add(('output: {0}' -f $outPath))
            $captureLines.Add(('bytes: {0}' -f $size))
            $captureLines.Add(('png signature: {0}' -f $pngOk))
            $captureLines.Add(('stderr: {0}' -f $stderrText.Trim()))

            if ($exitCode -ne 0 -or $size -eq 0) {
                Remove-Item -LiteralPath $outPath -Force
                Add-Result -Step '5 screenshot capture' -Status 'FAIL' -Detail ('adb exit {0}, no image (log: {1})' -f $exitCode, $captureLog)
            } elseif (-not $pngOk) {
                Add-Result -Step '5 screenshot capture' -Status 'FAIL' -Detail ('{0} is not a valid PNG ({1} bytes)' -f $fileName, $size)
            } else {
                Add-Result -Step '5 screenshot capture' -Status 'PASS' -Detail ('{0} ({1} bytes)' -f $fileName, $size)
            }
        }
    }
    $captureLines | Set-Content -LiteralPath $captureLog
}

# --------------------------------------------------------------- 6 placeholder audit
Write-Host ''
Write-Host '== 6 placeholder audit (added lines) ==' -ForegroundColor Cyan
$placeholderPattern = 'unsplash|picsum|placeholder|placehold|lorem|TODO|coming soon'
$auditLog = Join-Path $LogDir '6-placeholder-audit.log'
$diffLines = @(& git diff -U0 2>&1)
$diffCode = $LASTEXITCODE
$currentFile = '(unknown)'
$hits = New-Object System.Collections.Generic.List[string]
foreach ($line in $diffLines) {
    $text = [string]$line
    if ($text -match '^\+\+\+ b/(.+)$') { $currentFile = $Matches[1]; continue }
    if ($text -match '^\+\+\+ /dev/null$') { continue }
    if (-not $text.StartsWith('+')) { continue }
    if (Select-String -InputObject $text -Pattern $placeholderPattern -Quiet) {
        $hits.Add(('{0}: {1}' -f $currentFile, $text))
    }
}
$auditLines = @(('# added-line placeholder audit: {0} hit(s)' -f $hits.Count)) + @($hits)
$auditLines | Set-Content -LiteralPath $auditLog
foreach ($hit in $hits) { Write-Host ('  HIT {0}' -f $hit) -ForegroundColor Yellow }
if ($diffCode -ne 0) {
    Add-Result -Step '6 placeholder audit' -Status 'FAIL' -Detail ('git diff exit {0}' -f $diffCode)
} elseif ($hits.Count -eq 0) {
    Add-Result -Step '6 placeholder audit' -Status 'PASS' -Detail 'no placeholder markers in added lines'
} elseif ($StrictPlaceholders) {
    Add-Result -Step '6 placeholder audit' -Status 'FAIL' -Detail ('{0} hit(s) (log: {1})' -f $hits.Count, $auditLog)
} else {
    Add-Result -Step '6 placeholder audit' -Status 'PASS' -Detail ('{0} hit(s), report-only (use -StrictPlaceholders to fail)' -f $hits.Count)
}

# --------------------------------------------------------------- 7 working tree
Write-Host ''
Write-Host '== 7 working tree ==' -ForegroundColor Cyan
$statusLog = Join-Path $LogDir '7-git-status.log'
$status = @(& git status --porcelain 2>&1)
$gitCode = $LASTEXITCODE
$statusLines = @($status | ForEach-Object { ([string]$_).TrimEnd() } | Where-Object { $_ -ne '' })
$statusLogLines = New-Object System.Collections.Generic.List[string]
$statusLogLines.Add(('# git status --porcelain: {0} entries' -f $statusLines.Count))
foreach ($statusLine in $statusLines) { $statusLogLines.Add($statusLine) }

if ($gitCode -ne 0) {
    Add-Result -Step '7 working tree' -Status 'FAIL' -Detail ('git status exit {0}' -f $gitCode)
} elseif (-not $BaselinePath) {
    Add-Result -Step '7 working tree' -Status 'PASS' -Detail ('{0} entries, no baseline (full list: {1})' -f $statusLines.Count, $statusLog)
} else {
    $baselineLines = @(Get-Content -LiteralPath $BaselinePath | ForEach-Object { $_.TrimEnd() } | Where-Object { $_ -ne '' })
    $comparison = Compare-Object -ReferenceObject $baselineLines -DifferenceObject $statusLines
    $added = @($comparison | Where-Object { $_.SideIndicator -eq '=>' } | ForEach-Object { $_.InputObject })
    $removed = @($comparison | Where-Object { $_.SideIndicator -eq '<=' } | ForEach-Object { $_.InputObject })
    $statusLogLines.Add(('# vs baseline {0}: {1} added, {2} removed' -f $BaselinePath, $added.Count, $removed.Count))
    foreach ($entry in $added) {
        Write-Host ('  + {0}' -f $entry) -ForegroundColor Yellow
        $statusLogLines.Add(('+ {0}' -f $entry))
    }
    foreach ($entry in $removed) {
        Write-Host ('  - {0}' -f $entry) -ForegroundColor Yellow
        $statusLogLines.Add(('- {0}' -f $entry))
    }
    $drift = $added.Count + $removed.Count
    if ($StrictTree -and $drift -gt 0) {
        Add-Result -Step '7 working tree' -Status 'FAIL' -Detail ('{0} added / {1} removed vs baseline' -f $added.Count, $removed.Count)
    } else {
        Add-Result -Step '7 working tree' -Status 'PASS' -Detail ('{0} added / {1} removed vs baseline' -f $added.Count, $removed.Count)
    }
}
$statusLogLines | Set-Content -LiteralPath $statusLog

# --------------------------------------------------------------- summary
Write-Summary
