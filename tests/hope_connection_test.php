<?php
declare(strict_types=1);
if(PHP_SAPI!=='cli') { http_response_code(403); exit; }
function app_config(): array { return ['integrations'=>['hope_dapur_token'=>str_repeat('c',64)]]; }
require_once __DIR__.'/../core/hope_dapur_connection.php';
putenv('HOPE_DAPUR_API_TOKEN');
if(hope_dapur_token()!==str_repeat('c',64) || !hope_dapur_token_ready()) throw new RuntimeException('Config fallback gagal');
putenv('HOPE_DAPUR_API_TOKEN='.str_repeat('e',64));
if(hope_dapur_token()!==str_repeat('e',64)) throw new RuntimeException('Prioritas environment gagal');
putenv('HOPE_DAPUR_API_TOKEN=short');
if(hope_dapur_token_ready()) throw new RuntimeException('Token pendek diterima');
putenv('HOPE_DAPUR_API_TOKEN');
echo "OK: konfigurasi integrasi\n";
