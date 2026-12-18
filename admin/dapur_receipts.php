<?php
require_once __DIR__.'/../core/auth.php';
require_once __DIR__.'/../core/csrf.php';
require_once __DIR__.'/../core/inventory.php';
require_once __DIR__.'/../core/dapur_receipt_schema.php';
start_secure_session();require_admin();$u=current_user();
$uid=(int)($u['id']??0);
if(!has_menu_access($uid,'inventory','view')){http_response_code(403);exit('Akses ditolak.');}
$canReceive=has_menu_access($uid,'inventory','approve')||current_user_is_owner();
$db=db();$db->exec("SET time_zone='+07:00'");$err='';
// Handle a deployment before the SQL migration instead of querying absent tables.
try{$missing=dapur_receipt_schema_missing($db);}
catch(Throwable $e){error_log('Dapur receipt schema check: '.$e->getMessage());http_response_code(503);exit('Pemeriksaan database penerimaan gagal. Hubungi administrator.');}
if($missing){
    if($_SERVER['REQUEST_METHOD']==='POST' && ($_POST['action']??'')==='install_schema'){
        csrf_check();
        if(!current_user_is_owner()){http_response_code(403);exit('Akses ditolak.');}
        if(($_POST['backup_confirmed']??'')!=='1')$err='Konfirmasikan backup database terlebih dahulu.';
        else try{dapur_receipt_install_schema($db);redirect(base_url('admin/dapur_receipts.php'));}
        catch(Throwable $e){error_log('Dapur receipt migration: '.$e->getMessage());$err='Migrasi belum selesai. Periksa log server dan izin CREATE TABLE database. Aman dicoba kembali.';}
    }
    ?><!doctype html><html lang="id"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Aktivasi penerimaan Dapur</title><link rel="stylesheet" href="<?=e(asset_url('assets/app.css'))?>"></head><body><div class="app-shell"><?php include __DIR__.'/partials_sidebar.php';?><main class="main"><h1>Penerimaan Dapur Adena</h1><div class="card"><h2>Aktivasi modul</h2><p>Database penerimaan belum dimigrasikan. Hanya tabel baru integrasi yang akan dibuat. Stok dan produk existing tidak berubah.</p><?php if($err!==''):?><p><?=e($err)?></p><?php endif;?><?php if(current_user_is_owner()):?><form method="post"><input type="hidden" name="_csrf" value="<?=e(csrf_token())?>"><input type="hidden" name="action" value="install_schema"><label><input type="checkbox" name="backup_confirmed" value="1" required> Saya sudah membuat backup database.</label><p><button class="btn">Aktifkan / Migrasi Penerimaan Dapur</button></p></form><?php else:?><p>Hubungi Owner untuk mengaktifkan modul.</p><?php endif;?></div></main></div><script defer src="<?=e(asset_url('assets/app.js'))?>"></script></body></html><?php
    exit;
}
if($_SERVER['REQUEST_METHOD']==='POST'){
    csrf_check(); if(!$canReceive){http_response_code(403);exit('Akses ditolak.');}
    try{
        $id=(int)($_POST['shipment_id']??0);$key=(string)($_POST['receipt_key']??'');$qty=$_POST['qty']??null;
        if(!preg_match('/^[a-f0-9]{32}$/D',$key)||!is_numeric($qty)||!is_finite((float)$qty)||(float)$qty<=0)throw new DomainException('Jumlah penerimaan tidak valid.');
        $qty=round((float)$qty,4); if($qty<=0)throw new DomainException('Jumlah penerimaan terlalu kecil.');
        $db->beginTransaction();
        $q=$db->prepare('SELECT * FROM dapur_incoming_shipments WHERE id=? FOR UPDATE');$q->execute([$id]);$s=$q->fetch();if(!$s)throw new DomainException('Pengiriman tidak ditemukan.');
        $q=$db->prepare('SELECT shipment_id,qty FROM dapur_incoming_receipts WHERE receipt_key=?');$q->execute([$key]);$old=$q->fetch();
        if($old){if((int)$old['shipment_id']!==$id||abs((float)$old['qty']-$qty)>0.00001)throw new DomainException('Konflik penerimaan.');$db->commit();redirect(base_url('admin/dapur_receipts.php'));}
        $q=$db->prepare('SELECT COALESCE(SUM(qty),0) FROM dapur_incoming_receipts WHERE shipment_id=?');$q->execute([$id]);$received=(float)$q->fetchColumn();
        if($received+$qty>(float)$s['qty']+0.00001)throw new DomainException('Jumlah melebihi sisa pengiriman.');
        $q=$db->prepare("SELECT id,base_unit FROM products WHERE id=? AND product_type='raw_material' AND track_stock=1 FOR UPDATE");$q->execute([$s['product_id']]);$product=$q->fetch();if(!$product||$product['base_unit']!==$s['unit'])throw new DomainException('Produk atau satuan sudah berubah.');
        $q=$db->prepare('INSERT INTO dapur_incoming_receipts(shipment_id,receipt_key,qty,received_at,received_by,received_by_id) VALUES(?,?,?,NOW(),?,?)');$q->execute([$id,$key,$qty,(string)($u['name']??'Admin'),$uid]);$rid=(int)$db->lastInsertId();
        add_stock_ledger(['branch_id'=>(int)$s['branch_id'],'product_id'=>(int)$s['product_id'],'trans_type'=>'dapur_receipt','ref_table'=>'dapur_incoming_receipts','ref_id'=>$rid,'qty_in'=>$qty,'qty_out'=>0,'unit_cost'=>(float)$s['transfer_price'],'note'=>$s['shipment_no'],'created_by'=>$uid]);
        $db->commit();redirect(base_url('admin/dapur_receipts.php'));
    }catch(Throwable $e){if($db->inTransaction())$db->rollBack();$err=$e->getMessage();}
}
try{$rows=$db->query('SELECT s.*,p.name,b.branch_name,(SELECT COALESCE(SUM(qty),0) FROM dapur_incoming_receipts WHERE shipment_id=s.id) received_qty FROM dapur_incoming_shipments s JOIN products p ON p.id=s.product_id JOIN branches b ON b.id=s.branch_id ORDER BY s.id DESC LIMIT 500')->fetchAll();}
catch(Throwable $e){error_log('Dapur receipt list: '.$e->getMessage());$rows=[];$err='Gagal membaca data penerimaan. Periksa migrasi inventory dan log server.';http_response_code(503);}
?><!doctype html><html lang="id"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1"><title>Penerimaan Dapur Adena</title><link rel="stylesheet" href="<?=e(asset_url('assets/app.css'))?>"></head><body><div class="app-shell"><?php include __DIR__.'/partials_sidebar.php';?><main class="main"><h1>Penerimaan Dapur Adena</h1><?php if($err):?><p><?=e($err)?></p><?php endif;?><div class="card" style="overflow:auto"><table class="table"><thead><tr><th>Pengiriman</th><th>Cabang</th><th>Produk</th><th>Dikirim</th><th>Diterima</th><th>Selisih</th><th>HPP Dapur</th><th>Harga Transfer</th><th>Aksi</th></tr></thead><tbody><?php foreach($rows as $r):$remaining=(float)$r['qty']-(float)$r['received_qty'];?><tr><td><?=e($r['shipment_no'])?><br><?=e($r['created_at'])?></td><td><?=e($r['branch_name'])?></td><td><?=e($r['name'])?></td><td><?=e($r['qty'].' '.$r['unit'])?></td><td><?=e($r['received_qty'])?></td><td><?=e((string)$remaining)?></td><td><?=e($r['unit_cost'])?></td><td><?=e($r['transfer_price'])?></td><td><?php if($remaining>0&&$canReceive):?><form method="post"><input type="hidden" name="_csrf" value="<?=e(csrf_token())?>"><input type="hidden" name="receipt_key" value="<?=bin2hex(random_bytes(16))?>"><input type="hidden" name="shipment_id" value="<?=(int)$r['id']?>"><input name="qty" type="number" step="0.0001" min="0.0001" max="<?=e((string)$remaining)?>" required><button class="btn">Konfirmasi penerimaan</button></form><?php else:?><?= $remaining<=0?'Diterima':'Menunggu persetujuan'?><?php endif;?></td></tr><?php endforeach;?></tbody></table></div></main></div><script defer src="<?=e(asset_url('assets/app.js'))?>"></script></body></html>
