<?php
require_once __DIR__.'/../core/auth.php';
require_once __DIR__.'/../core/csrf.php';
require_once __DIR__.'/../core/inventory.php';
require_once __DIR__.'/../core/dapur_receipt_schema.php';
require_once __DIR__.'/../core/hope_dapur_connection.php';
start_secure_session();require_admin();$u=current_user();
$uid=(int)($u['id']??0);
if(!has_menu_access($uid,'inventory','view')){http_response_code(403);exit('Akses ditolak.');}
$canReceive=has_menu_access($uid,'inventory','approve')||current_user_is_owner();
$db=db();
$err='';
$missing=[];
$schemaReady=false;
$schemaChecked=false;
$rows=[];
$listLoaded=false;
$isOwner=current_user_is_owner();
$connectionReport=null;

// Keep the page layout visible even if the schema check or migration fails.
try{
    $db->exec("SET time_zone='+07:00'");
    $missing=dapur_receipt_schema_missing($db);
    $schemaChecked=true;
    $schemaReady=!$missing;
}catch(Throwable $e){
    error_log('Dapur receipt schema check: '.$e->getMessage());
    http_response_code(503);
    $err='Pemeriksaan database penerimaan gagal. Hubungi administrator.';
}

if($_SERVER['REQUEST_METHOD']==='POST' && ($_POST['action']??'')==='diagnose'){
    csrf_check();
    $connectionReport=['checked_at'=>date('Y-m-d H:i:s'),'remote'=>null,'error'=>''];
    try {
        $connectionReport['remote']=hope_dapur_request('https://dapur.adena.co.id/api/hope_status.php');
    } catch(Throwable $e) {
        $connectionReport['error']=$e->getMessage();
    }
}elseif($_SERVER['REQUEST_METHOD']==='POST' && $schemaChecked && ($_POST['action']??'')==='install_schema'){
    csrf_check();
    if(!$isOwner){http_response_code(403);exit('Akses ditolak.');}
    if($schemaReady){redirect(base_url('admin/dapur_receipts.php'));}
    if(($_POST['backup_confirmed']??'')!=='1'){
        $err='Konfirmasikan backup database terlebih dahulu.';
    }else{
        try{
            dapur_receipt_install_schema($db);
            redirect(base_url('admin/dapur_receipts.php'));
        }catch(Throwable $e){
            error_log('Dapur receipt migration: '.$e->getMessage());
            $err='Migrasi belum selesai. Periksa log server dan izin CREATE TABLE database. Aman dicoba kembali.';
        }
    }
}elseif($_SERVER['REQUEST_METHOD']==='POST' && $schemaReady){
    csrf_check();
    if(!$canReceive){http_response_code(403);exit('Akses ditolak.');}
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
if($schemaReady){
    try{
        $rows=$db->query('SELECT s.*,p.name,b.branch_name,(SELECT COALESCE(SUM(qty),0) FROM dapur_incoming_receipts WHERE shipment_id=s.id) received_qty FROM dapur_incoming_shipments s JOIN products p ON p.id=s.product_id JOIN branches b ON b.id=s.branch_id ORDER BY s.id DESC LIMIT 500')->fetchAll();
        $listLoaded=true;
    }catch(Throwable $e){
        error_log('Dapur receipt list: '.$e->getMessage());
        $err='Gagal membaca data penerimaan. Periksa migrasi inventory dan log server.';
        http_response_code(503);
    }
}
$customCss=setting('custom_css','');
?>
<!doctype html>
<html lang="id">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width,initial-scale=1">
  <title>Penerimaan Dapur Adena</title>
  <link rel="icon" href="<?=e(favicon_url())?>">
  <link rel="stylesheet" href="<?=e(asset_url('assets/app.css'))?>">
  <style><?=$customCss?></style>
</head>
<body>
<div class="container">
  <?php include __DIR__.'/partials_sidebar.php'; ?>
  <div class="main">
    <div class="topbar"><button class="btn" data-toggle-sidebar type="button">Menu</button></div>
    <div class="content">
      <div class="card" style="margin-bottom:16px">
        <h3 style="margin-top:0">Penerimaan Dapur Adena</h3>
        <p style="margin-bottom:0;color:var(--muted)">Konfirmasi bahan baku yang dikirim dari Dapur Adena untuk menambah stok HOPe.</p>
      </div>
      <div class="card" style="margin-bottom:16px">
        <h3>Status integrasi Dapur</h3>
        <p>Token server <b><?=hope_dapur_token_ready()?'Tersedia':'Belum dikonfigurasi'?></b></p>
        <p>Database penerimaan <b><?=$schemaReady?'Aktif':'Belum aktif'?></b></p>
        <?php if($connectionReport): ?>
          <p>Terakhir diperiksa <?=e($connectionReport['checked_at'])?></p>
          <p>API Dapur <b><?=$connectionReport['remote']?'Terhubung':'Belum terhubung'?></b></p>
          <?php if($connectionReport['remote']): ?>
            <p>Engine Dapur <b><?=!empty($connectionReport['remote']['engine_ready'])?'Aktif':'Belum aktif'?></b></p>
          <?php endif; ?>
          <?php if($connectionReport['error']!==''): ?><p role="alert"><?=e($connectionReport['error'])?></p><?php endif; ?>
        <?php endif; ?>
        <form method="post">
          <input type="hidden" name="_csrf" value="<?=e(csrf_token())?>">
          <input type="hidden" name="action" value="diagnose">
          <button class="btn" type="submit">Periksa koneksi</button>
        </form>
      </div>
      <?php if($err!==''): ?>
        <div class="card" role="alert" style="margin-bottom:16px;border-color:#fecaca;background:#fef2f2;color:#991b1b"><?=e($err)?></div>
      <?php endif; ?>

      <?php if($schemaChecked && !$schemaReady): ?>
        <div class="card">
          <h3 style="margin-top:0">Aktivasi modul</h3>
          <p>Database penerimaan belum dimigrasikan. Hanya tabel baru integrasi yang akan dibuat. Stok dan produk existing tidak berubah.</p>
          <?php if($isOwner): ?>
            <p><a href="<?=e(base_url('admin/backup.php'))?>">Backup Database</a></p>
            <form method="post">
              <input type="hidden" name="_csrf" value="<?=e(csrf_token())?>">
              <input type="hidden" name="action" value="install_schema">
              <label class="checkbox-row"><input type="checkbox" name="backup_confirmed" value="1" required> Saya sudah membuat backup database.</label>
              <p><button class="btn" type="submit">Aktifkan / Migrasi Penerimaan Dapur</button></p>
            </form>
          <?php else: ?>
            <p>Hubungi Owner untuk mengaktifkan modul.</p>
          <?php endif; ?>
        </div>
      <?php elseif($listLoaded): ?>
        <div class="card" style="overflow:auto">
          <h3 style="margin-top:0">Daftar pengiriman</h3>
          <table class="table">
            <thead><tr><th>Pengiriman</th><th>Cabang</th><th>Produk</th><th>Dikirim</th><th>Diterima</th><th>Selisih</th><th>HPP Dapur</th><th>Harga Transfer</th><th>Aksi</th></tr></thead>
            <tbody>
              <?php if(!$rows): ?>
                <tr><td colspan="9" style="text-align:center;color:var(--muted);padding:28px">Belum ada pengiriman dari Dapur Adena.</td></tr>
              <?php endif; ?>
              <?php foreach($rows as $r):
                  $remaining=max(0,round((float)$r['qty']-(float)$r['received_qty'],4));
                  $readyToReceive=$remaining>0&&$canReceive;
              ?>
                <tr>
                  <td><?=e($r['shipment_no'])?><br><small><?=e($r['created_at'])?></small></td>
                  <td><?=e($r['branch_name'])?></td>
                  <td><?=e($r['name'])?></td>
                  <td><?=e($r['qty'].' '.$r['unit'])?></td>
                  <td><?=e($r['received_qty'].' '.$r['unit'])?></td>
                  <td><?=e((string)$remaining.' '.$r['unit'])?></td>
                  <td><?=e((string)$r['unit_cost'])?></td>
                  <td><?=e((string)$r['transfer_price'])?></td>
                  <td>
                    <?php if($readyToReceive): ?>
                      <form method="post" class="row" style="min-width:180px" data-confirm="Konfirmasi jumlah penerimaan? Stok HOPe akan bertambah.">
                        <input type="hidden" name="_csrf" value="<?=e(csrf_token())?>">
                        <input type="hidden" name="receipt_key" value="<?=bin2hex(random_bytes(16))?>">
                        <input type="hidden" name="shipment_id" value="<?=(int)$r['id']?>">
                        <label for="qty-<?=(int)$r['id']?>">Jumlah diterima (<?=e($r['unit'])?>)</label>
                        <input id="qty-<?=(int)$r['id']?>" name="qty" type="number" step="0.0001" min="0.0001" max="<?=e(number_format($remaining,4,'.',''))?>" required>
                        <button class="btn" type="submit">Konfirmasi penerimaan</button>
                      </form>
                    <?php else: ?>
                      <span class="badge"><?=$remaining<=0?'Diterima':'Menunggu persetujuan'?></span>
                    <?php endif; ?>
                  </td>
                </tr>
              <?php endforeach; ?>
            </tbody>
          </table>
        </div>
      <?php endif; ?>
    </div>
  </div>
</div>
<script defer src="<?=e(asset_url('assets/app.js'))?>"></script>
</body>
</html>
