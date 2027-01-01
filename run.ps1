$ErrorActionPreference = 'Continue'
Set-Content page.html '<!doctype html><title>boxes</title><body><div contenteditable id=d style="width:600px;height:200px;border:1px solid"></div><script>d.focus()</script>'
Set-Content area.html '<!doctype html><title>area</title><body><textarea autofocus rows=8 cols=60></textarea>'
Set-Content note.txt ''
$edge = "${env:ProgramFiles(x86)}\Microsoft\Edge\Application\msedge.exe"
function Test($name, $file, $argsList, $how) {
  Write-Host "=== $name $how"
  $app = Start-Process $file -ArgumentList $argsList -PassThru
  $t = Start-Process .\uiatest.exe -ArgumentList "x$how" -PassThru -NoNewWindow -RedirectStandardOutput out.txt
  if ($how) { $t.Kill(); $t = Start-Process .\uiatest.exe -ArgumentList $how -PassThru -NoNewWindow -RedirectStandardOutput out.txt }
  Start-Sleep 5
  $sh = New-Object -ComObject WScript.Shell; $null = $sh.AppActivate($app.Id)
  $t.WaitForExit(90000) | Out-Null
  Get-Content out.txt
  Get-Process notepad, msedge -ErrorAction SilentlyContinue | Stop-Process -Force
  Start-Sleep 2
}
Test notepad notepad.exe "$PWD\note.txt" ''
$e = "--user-data-dir=$PWD\profile", '--no-first-run', '--disable-sync', '--new-window'
Test edge-editable $edge ($e + "$PWD\page.html") ''
Test edge-textarea $edge ($e + "$PWD\area.html") ''
