param(
    [Parameter(Mandatory)] [string] $Dump,
    [Parameter(Mandatory)] [string] $Php,
    [Parameter(Mandatory)] [string] $MariaDbBin,
    [int] $DatabasePort = 33488,
    [int] $HttpPort = 18488,
    [int] $SmtpPort = 25488
)
$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent $PSScriptRoot
$fixture = Join-Path ([System.IO.Path]::GetTempPath()) ('hope-pos-fixture-' + [guid]::NewGuid().ToString('N'))
$site = Join-Path $fixture 'site'
$data = Join-Path $fixture 'db'
New-Item -ItemType Directory -Path $fixture, $site | Out-Null
$dumpCopy = Join-Path $fixture 'baseline.sql'
# Accept only the structure file. Reject a dump which selects a database or includes existing rows.
$dumpText = Get-Content -LiteralPath $Dump -Raw
if ($dumpText -match '(?im)^\s*(USE\s+|CREATE\s+DATABASE|DROP\s+|INSERT\s+INTO|REPLACE\s+INTO)') {
    throw 'The POS test requires a structure-only dump.'
}
[System.IO.File]::WriteAllText($dumpCopy, $dumpText)
foreach ($folder in 'core','config','api','lib','pos','assets') {
    Copy-Item -LiteralPath (Join-Path $repo $folder) -Destination $site -Recurse
}
New-Item -ItemType Directory -Path (Join-Path $site 'admin') | Out-Null
New-Item -ItemType Directory -Path (Join-Path $site 'install') | Out-Null
Copy-Item -LiteralPath (Join-Path $repo 'install/index.php') -Destination (Join-Path $site 'install/index.php')
foreach ($file in 'pos_android.php','pos_daily_report.php','stock_opname.php','partials_sidebar.php','customers.php','sales.php','dashboard.php') {
    Copy-Item -LiteralPath (Join-Path $repo "admin/$file") -Destination (Join-Path $site 'admin')
}
foreach ($file in 'download.php','adm.php','auth.php','customer.php','invite.php','profile.php') {
    Copy-Item -LiteralPath (Join-Path $repo $file) -Destination $site
}
Copy-Item -LiteralPath (Join-Path $repo 'db/updates_pos_android_offline.sql') -Destination $fixture
Copy-Item -LiteralPath (Join-Path $repo 'db/updates_pos_stock_opname_reports.sql') -Destination $fixture

$phpDir = Split-Path -Parent $Php
$ini = Join-Path $fixture 'php.ini'
@"
extension_dir="$(Join-Path $phpDir 'ext')"
extension=pdo_mysql
extension=fileinfo
extension=mbstring
display_errors=Off
log_errors=On
session.save_path="$fixture"
sys_temp_dir="$fixture"
"@ | Set-Content -Encoding utf8NoBOM -LiteralPath $ini
$phpOptions = @('-c', $ini)
$env:HOPE_UPLOAD_BASE = Join-Path $fixture 'uploads'
$env:HOPE_POS_FIXTURE_URL = "http://127.0.0.1:$HttpPort"
$env:HOPE_POS_FIXTURE_CONFIG = Join-Path $fixture 'config.php'
@"
<?php
return [
  'app' => ['name' => 'HOPe Fixture', 'base_url' => '$env:HOPE_POS_FIXTURE_URL'],
  'uploads' => ['base_path' => '$env:HOPE_UPLOAD_BASE'],
  'db' => ['host' => '127.0.0.1', 'port' => $DatabasePort, 'name' => 'hope_pos_offline_test',
    'charset' => 'utf8mb4', 'user' => 'root', 'pass' => ''],
  'pos_android' => ['enabled' => true, 'tls_proxy_ip' => '127.0.0.1', 'offline_seconds' => 3600,
    'sync_seconds' => 86400, 'devices' => ['a90f67a7-2d81-493f-a28d-cddf11ab98a1' => ['branch_id' => 1, 'user_ids' => [1,2]]]]
];
"@ | Set-Content -Encoding utf8NoBOM -LiteralPath $env:HOPE_POS_FIXTURE_CONFIG
@'
<?php
require __DIR__ . '/core/auth.php';
require __DIR__ . '/core/csrf.php';
start_secure_session();
$_SESSION['user'] = ['id' => 1, 'name' => 'Kasir Uji', 'role' => 'owner', 'role_key' => 'owner', 'role_id' => 1];
echo json_encode(['cookie' => session_name() . '=' . session_id(), 'csrf' => csrf_token()]);
'@ | Set-Content -Encoding utf8NoBOM -LiteralPath (Join-Path $site 'fixture-web-session.php')

# Replace only reCAPTCHA verification in the disposable copy. SMTP goes to loopback.
$fixtureFunctions = Join-Path $site 'core/functions.php'
$functionText = [System.IO.File]::ReadAllText($fixtureFunctions)
$functionText.Replace('  $diagnostic = [];', '  if ($secret === "fixture-secret") return $token === "fixture-token";' + [Environment]::NewLine + '  $diagnostic = [];') |
    Set-Content -Encoding utf8NoBOM -LiteralPath $fixtureFunctions
$env:HOPE_FIXTURE_SMTP_PORT = "$SmtpPort"
$env:HOPE_FIXTURE_MAIL = Join-Path $fixture 'mail.txt'
@'
<?php
$server = stream_socket_server('tcp://127.0.0.1:' . getenv('HOPE_FIXTURE_SMTP_PORT'));
if (!$server) exit(1);
while ($client = stream_socket_accept($server, -1)) {
  fwrite($client, "220 fixture\r\n");
  $auth = 0;
  $message = null;
  while (($line = fgets($client)) !== false) {
    $line = rtrim($line, "\r\n");
    if ($message !== null) {
      if ($line !== '.') {
        $message .= $line . "\n";
        continue;
      }
      file_put_contents(getenv('HOPE_FIXTURE_MAIL'), $message, LOCK_EX);
      $message = null;
    } elseif ($line === 'QUIT') {
      fwrite($client, "221 bye\r\n");
      break;
    } elseif ($line === 'DATA') {
      $message = '';
      fwrite($client, "354 send message\r\n");
      continue;
    } elseif ($line === 'AUTH LOGIN' || $auth === 1) {
      $auth++;
      fwrite($client, "334 credentials\r\n");
      continue;
    } elseif ($auth === 2) {
      $auth = 0;
      fwrite($client, "235 authenticated\r\n");
      continue;
    }
    fwrite($client, "250 ok\r\n");
  }
  fclose($client);
}
'@ | Set-Content -Encoding utf8NoBOM -LiteralPath (Join-Path $fixture 'smtp.php')

$database = $null
$http = $null
$smtp = $null
try {
    & (Join-Path $MariaDbBin 'mariadb-install-db.exe') "--datadir=$data" "--port=$DatabasePort"
    if ($LASTEXITCODE -ne 0) { throw 'Could not initialize disposable MariaDB.' }
    $database = Start-Process -PassThru -WindowStyle Hidden -FilePath (Join-Path $MariaDbBin 'mariadbd.exe') -ArgumentList @(
        '--no-defaults', "--datadir=`"$data`"", '--bind-address=127.0.0.1', "--port=$DatabasePort", '--console'
    ) -RedirectStandardError (Join-Path $fixture 'db.log') -RedirectStandardOutput (Join-Path $fixture 'db.out')
    $client = Join-Path $MariaDbBin 'mariadb.exe'
    $dbOptions = @('--protocol=tcp', '-h', '127.0.0.1', '-P', "$DatabasePort", '-u', 'root', '--connect-timeout=2', '--abort-source-on-error')
    $ready = $false
    foreach ($attempt in 1..15) {
        & $client @dbOptions -e 'SELECT 1' *> $null
        if ($LASTEXITCODE -eq 0) { $ready = $true; break }
        Start-Sleep -Milliseconds 400
    }
    if (!$ready -or $database.HasExited) { throw 'Disposable MariaDB did not start.' }

    & $client @dbOptions -e 'CREATE DATABASE hope_pos_offline_test'
    if ($LASTEXITCODE -ne 0) { throw 'Could not create the fixture database.' }
    foreach ($file in 'baseline.sql','updates_pos_android_offline.sql','updates_pos_android_offline.sql','updates_pos_stock_opname_reports.sql') {
        $source = (Join-Path $fixture $file).Replace('\','/')
        & $client @dbOptions hope_pos_offline_test -e "source $source"
        if ($LASTEXITCODE -ne 0) { throw "Failed to apply fixture SQL $file" }
    }

    $smtp = Start-Process -PassThru -WindowStyle Hidden -FilePath $Php -ArgumentList (
        @('-c', "`"$ini`"", "`"$(Join-Path $fixture 'smtp.php')`"")
    ) -RedirectStandardError (Join-Path $fixture 'smtp.log') -RedirectStandardOutput (Join-Path $fixture 'smtp.out')
    $http = Start-Process -PassThru -WindowStyle Hidden -FilePath $Php -Environment @{
        HOPE_CONFIG_FILE = $env:HOPE_POS_FIXTURE_CONFIG
        HOPE_UPLOAD_BASE = $null
    } -ArgumentList (
        @('-c', "`"$ini`"", '-S', "127.0.0.1:$HttpPort", '-t', "`"$site`"")
    ) -RedirectStandardError (Join-Path $fixture 'http.log') -RedirectStandardOutput (Join-Path $fixture 'http.out')
    Start-Sleep -Milliseconds 1200
    if ($http.HasExited) { throw 'Fixture PHP server did not start.' }
    if ($smtp.HasExited) { throw 'Fixture SMTP server did not start.' }
    & $Php @phpOptions (Join-Path $PSScriptRoot 'pos_android_offline_test.php')
    if ($LASTEXITCODE -ne 0) { throw 'POS fixture test failed.' }
} catch {
    $httpLog = Join-Path $fixture 'http.log'
    if (Test-Path -LiteralPath $httpLog) { Get-Content -LiteralPath $httpLog -Tail 20 | Write-Output }
    throw
} finally {
    if ($smtp -and !$smtp.HasExited) { Stop-Process -Id $smtp.Id }
    if ($http -and !$http.HasExited) { Stop-Process -Id $http.Id }
    if ($database -and !$database.HasExited) { Stop-Process -Id $database.Id }
    Write-Output "Disposable fixture and logs at $fixture"
}
