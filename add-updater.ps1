# Adds the Aura Points updater to a Prism Launcher / MultiMC instance you already have, or updates it.
#
#   irm https://raw.githubusercontent.com/ToastbutBuried/aura-points-installer/main/add-updater.ps1 | iex
& {
	$ErrorActionPreference = 'Stop'
	$ProgressPreference = 'SilentlyContinue'
	[Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
	$raw = 'https://raw.githubusercontent.com/ToastbutBuried/aura-points-installer/main'
	$cmd = 'PreLaunchCommand=\"$INST_JAVA\" -jar \"$INST_DIR/aura-updater.jar\" \"$INST_MC_DIR/mods\"'

	# the launcher rewrites instance.cfg when it closes, which would undo the change
	if (Get-Process prismlauncher, multimc -ErrorAction SilentlyContinue) {
		Write-Host 'Close Prism Launcher / MultiMC first, then run this again.'; return
	}

	$found = @()
	foreach ($root in "$env:APPDATA\PrismLauncher", "$env:USERPROFILE\scoop\persist\prismlauncher",
			"$env:USERPROFILE\MultiMC", "$env:USERPROFILE\Desktop\MultiMC", "$env:USERPROFILE\Downloads\MultiMC", 'C:\MultiMC') {
		$dir = 'instances'
		foreach ($c in "$root\prismlauncher.cfg", "$root\multimc.cfg") {
			if (Test-Path $c) { Get-Content $c | Where-Object { $_ -match '^InstanceDir=(.+)' } | ForEach-Object { $dir = $Matches[1].Trim('"') } }
		}
		if (-not [IO.Path]::IsPathRooted($dir)) { $dir = Join-Path $root $dir }
		if (Test-Path $dir) { $found += Get-ChildItem $dir -Directory | Where-Object { Test-Path (Join-Path $_.FullName 'instance.cfg') } }
	}
	if (-not $found) { Write-Host 'No Prism/MultiMC instances found.'; return }

	Write-Host 'Which instance?'
	for ($i = 0; $i -lt $found.Count; $i++) {
		$mark = ''
		$p = $found[$i].FullName
		if ((Test-Path "$p\minecraft\mods\aura-points*.jar") -or (Test-Path "$p\.minecraft\mods\aura-points*.jar")) { $mark = '  (has Aura Points)' }
		Write-Host "  $($i + 1)  $($found[$i].Name)$mark"
	}
	$n = 0
	if (-not [int]::TryParse((Read-Host 'Number'), [ref]$n) -or $n -lt 1 -or $n -gt $found.Count) { Write-Host 'No such instance.'; return }
	$inst = $found[$n - 1].FullName
	$cfg = Join-Path $inst 'instance.cfg'
	$lines = @(Get-Content $cfg -Encoding UTF8)

	# never replace somebody's own pre-launch command
	$old = ($lines -match '^PreLaunchCommand=') -replace '^PreLaunchCommand=', ''
	$own = [bool]($lines -match '^OverrideCommands=true')
	if ($own -and "$old" -and "$old" -notmatch 'aura-updater\.jar') {
		Write-Host "This instance already has its own pre-launch command, left as it is: $old"; return
	}
	if ($lines -notcontains '[General]') { Write-Host 'Unexpected instance.cfg, nothing changed.'; return }

	$jar = Join-Path $inst 'aura-updater.jar'
	Invoke-WebRequest -UseBasicParsing -Uri "$raw/aura-updater.jar" -OutFile "$jar.tmp"
	Move-Item -Force "$jar.tmp" $jar
	if ($own -and "$old" -match 'aura-updater\.jar') { Write-Host "Updater is up to date in $inst"; return }

	Copy-Item $cfg "$cfg.bak" -Force
	# commands that were switched off stay off: they are cleared when the override is switched on
	$drop = '^(OverrideCommands|PreLaunchCommand)='
	if (-not $own) { $drop = '^(OverrideCommands|PreLaunchCommand|PostExitCommand|WrapperCommand)=' }
	$new = foreach ($l in $lines) {
		if ($l -match $drop) { continue }
		$l
		if ($l -eq '[General]') { 'OverrideCommands=true'; $cmd }
	}
	[IO.File]::WriteAllLines($cfg, [string[]]$new)   # UTF-8 without a BOM
	Write-Host "Done: $($found[$n - 1].Name) now asks before installing a new Aura Points."
}
