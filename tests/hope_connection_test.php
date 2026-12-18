<?php
declare(strict_types=1);
if(PHP_SAPI!=='cli') exit(1);
$dir=sys_get_temp_dir().'/hope-test-'.bin2hex(random_bytes(8));
if(!mkdir($dir,0700)) throw new RuntimeException('test directory');
putenv('HOPE_DAPUR_PRIVATE_DIR='.$dir);
require_once __DIR__.'/../core/hope_dapur_connection.php';
$key=hope_dapur_token();
if(!preg_match('/^[a-f0-9]{64}$/D',$key)) throw new RuntimeException('key generation failed');
if(trim(file_get_contents($dir.'/hope-dapur-integration.key'))!==$key) throw new RuntimeException('key not persisted');
if((fileperms($dir.'/hope-dapur-integration.key') & 0077)!==0) throw new RuntimeException('key permissions insecure');
unlink($dir.'/hope-dapur-integration.key');
rmdir($dir);
echo "OK: key generated and stored privately\n";
