<?php
declare(strict_types=1);
require_once __DIR__.'/../core/db.php';
require_once __DIR__.'/../core/dapur_receipt_schema.php';
require_once __DIR__.'/../core/hope_dapur_connection.php';
header('Content-Type: application/json; charset=utf-8');
header('Cache-Control: no-store');
function dapur_response(array $data,int $code=200): never {http_response_code($code);echo json_encode($data,JSON_UNESCAPED_UNICODE);exit;}
$secret=hope_dapur_token();
$header=(string)($_SERVER['HTTP_AUTHORIZATION']??$_SERVER['REDIRECT_HTTP_AUTHORIZATION']??'');
if($header==='' && function_exists('apache_request_headers')){
    foreach(apache_request_headers() as $name=>$value) if(strtolower((string)$name)==='authorization') $header=(string)$value;
}
if(strlen($secret)<32 || !hash_equals('Bearer '.$secret,$header)) dapur_response(['ok'=>false],401);
try{
    $db=db(); $db->exec("SET time_zone='+07:00'"); $action=$_GET['action']??'';
    if($_SERVER['REQUEST_METHOD']==='GET' && $action==='status'){
        $missing=dapur_receipt_schema_missing($db);
        $db->query("SELECT id,name,product_type,base_unit,track_stock FROM products LIMIT 0");
        $db->query("SELECT id,branch_name,is_active FROM branches LIMIT 0");
        dapur_response(['ok'=>true,'catalog_ready'=>true,'receipt_ready'=>!$missing]);
    }
    if($_SERVER['REQUEST_METHOD']==='GET' && $action==='products'){
        $products=$db->query("SELECT id,name,product_type,base_unit FROM products WHERE product_type='raw_material' AND track_stock=1 ORDER BY id")->fetchAll();
        $branches=$db->query("SELECT id,branch_name FROM branches WHERE is_active=1 ORDER BY id")->fetchAll();
        dapur_response(['ok'=>true,'products'=>$products,'branches'=>$branches]);
    }
    if($_SERVER['REQUEST_METHOD']!=='POST'||$action!=='shipment') dapur_response(['ok'=>false],405);
    if(dapur_receipt_schema_missing($db)) dapur_response(['ok'=>false,'error'=>'receipt_schema_not_installed'],503);
    $p=json_decode(file_get_contents('php://input'),true,512,JSON_THROW_ON_ERROR);
    $no=(string)($p['shipment_no']??''); $pid=(int)($p['product_id']??0);$branch=(int)($p['branch_id']??0);$qty=$p['qty']??null;$cost=$p['unit_cost']??null;$price=$p['transfer_price']??null;$unit=(string)($p['unit']??'');
    if(!preg_match('/^HSH-[0-9]{8}-[A-F0-9]{16}$/D',$no)||$pid<=0||$branch<=0||!is_numeric($qty)||!is_numeric($cost)||!is_numeric($price)||!is_finite((float)$qty)||!is_finite((float)$cost)||!is_finite((float)$price)||(float)$qty<=0||(float)$cost<0||(float)$price<0) dapur_response(['ok'=>false],422);
    $db->beginTransaction();
    $q=$db->prepare("SELECT id,base_unit FROM products WHERE id=? AND product_type='raw_material' AND track_stock=1 FOR UPDATE");$q->execute([$pid]);$product=$q->fetch();
    $q=$db->prepare('SELECT id FROM branches WHERE id=? AND is_active=1');$q->execute([$branch]);
    if(!$product || $product['base_unit']!==$unit || !$q->fetch()) throw new DomainException('Product, unit or branch invalid');
    $q=$db->prepare('INSERT INTO dapur_incoming_shipments(shipment_no,product_id,branch_id,qty,unit,unit_cost,transfer_price) VALUES(?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE shipment_no=shipment_no');
    $q->execute([$no,$pid,$branch,$qty,$unit,$cost,$price]);
    $q=$db->prepare('SELECT * FROM dapur_incoming_shipments WHERE shipment_no=? FOR UPDATE');$q->execute([$no]);$s=$q->fetch();
    if((int)$s['product_id']!==$pid||(int)$s['branch_id']!==$branch||$s['unit']!==$unit||abs((float)$s['qty']-(float)$qty)>0.00001||abs((float)$s['unit_cost']-(float)$cost)>0.000001||abs((float)$s['transfer_price']-(float)$price)>0.001) throw new DomainException('Conflicting shipment');
    $q=$db->prepare('SELECT receipt_key,qty,received_at,received_by FROM dapur_incoming_receipts WHERE shipment_id=? ORDER BY id');$q->execute([$s['id']]);$receipts=$q->fetchAll();$db->commit();
    dapur_response(['ok'=>true,'receipts'=>$receipts]);
}catch(Throwable $e){if(isset($db)&&$db->inTransaction())$db->rollBack();error_log('Dapur integration: '.$e->getMessage());dapur_response(['ok'=>false],$e instanceof DomainException?409:500);}
