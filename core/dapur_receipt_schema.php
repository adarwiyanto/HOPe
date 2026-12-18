<?php
declare(strict_types=1);
require_once __DIR__.'/db.php';

const DAPUR_RECEIPT_TABLES=['dapur_incoming_shipments','dapur_incoming_receipts'];
function dapur_receipt_schema_missing(PDO $db): array {
    $q=$db->prepare('SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME IN (?,?)');
    $q->execute(DAPUR_RECEIPT_TABLES);
    return array_values(array_diff(DAPUR_RECEIPT_TABLES,$q->fetchAll(PDO::FETCH_COLUMN)));
}
function dapur_receipt_install_schema(PDO $db): void {
    if($db->inTransaction())throw new LogicException('Migrasi membutuhkan transaksi terpisah.');
    $lock='hope_dapur_receipt_schema_20261218';
    $q=$db->prepare('SELECT GET_LOCK(?,10)');$q->execute([$lock]);
    if((int)$q->fetchColumn()!==1)throw new RuntimeException('Migrasi sedang dijalankan. Coba kembali.');
    try{
        if(!dapur_receipt_schema_missing($db))return;
        $sql=file_get_contents(__DIR__.'/../db/updates_dapur_receipts.sql');
        if($sql===false)throw new RuntimeException('File migration tidak ditemukan.');
        $sql=preg_replace('/^\s*--.*$/m','',$sql);
        $statements=array_values(array_filter(array_map('trim',explode(';',$sql))));
        $seen=[];
        foreach($statements as $statement){
            if(!preg_match('/^CREATE TABLE IF NOT EXISTS ([a-z_]+)\s*\(/i',$statement,$m)||!in_array($m[1],DAPUR_RECEIPT_TABLES,true))throw new RuntimeException('Migration tidak sesuai daftar tabel penerimaan.');
            $seen[]=$m[1];
        }
        if(array_diff(DAPUR_RECEIPT_TABLES,$seen))throw new RuntimeException('File migration tidak lengkap.');
        foreach($statements as $statement)$db->exec($statement);
        if(dapur_receipt_schema_missing($db))throw new RuntimeException('Sebagian tabel belum terbentuk.');
    }finally{
        $q=$db->prepare('SELECT RELEASE_LOCK(?)');$q->execute([$lock]);
    }
}
