param(
    [Parameter(Mandatory = $true)][string]$Device,
    [string]$Adb = 'adb'
)

$ErrorActionPreference = 'Stop'
$component = 'com.projectortouchpad.lan/com.projectortouchpad.lan.ControlService'

function Run-Adb([string[]]$Commands) {
    $result = & $Adb -s $Device shell @Commands
    if ($LASTEXITCODE -ne 0) { throw "ADB shell failed ($LASTEXITCODE)" }
    return ($result -join "`n").Trim()
}

if (!(Run-Adb @('pm', 'path', 'com.projectortouchpad.lan')).StartsWith('package:')) {
    throw 'Install Projector Touchpad on the selected device first.'
}
$androidUser = Run-Adb @('am', 'get-current-user')
if ($androidUser -notmatch '^\d+$') { throw 'Could not determine the active Android user.' }
$settings = @('settings', '--user', $androidUser)
$getServices = $settings + @('get', 'secure', 'enabled_accessibility_services')
$before = Run-Adb $getServices
$existing = if ($before -eq 'null' -or !$before) { @() } else { @($before.Split(':')) }
if ($component -notin $existing) {
    $updated = (@($existing | Where-Object { $_ }) + $component) -join ':'
    if ((Run-Adb $getServices) -cne $before) { throw 'Android accessibility settings changed. Run again.' }
    [void](Run-Adb ($settings + @('put', 'secure', 'enabled_accessibility_services', $updated)))
}
$after = (Run-Adb $getServices).Split(':')
foreach ($service in (@($existing | Where-Object { $_ }) + $component)) {
    if ($service -cnotin $after) { throw "Could not verify service status: $service" }
}
if ((Run-Adb ($settings + @('get', 'secure', 'accessibility_enabled'))) -ne '1') {
    [void](Run-Adb ($settings + @('put', 'secure', 'accessibility_enabled', '1')))
}
$after
