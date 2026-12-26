<?php

const POS_ANDROID_DEVICE_PREFIX = 'pos_android_device:';

function pos_android_uuid(mixed $value): bool {
  return is_string($value) && preg_match('/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/D', $value) === 1;
}

function pos_android_enrollment(PDO $db, array $config, string $device): array {
  $stmt = $db->prepare('SELECT value FROM settings WHERE `key`=?');
  $stmt->execute([POS_ANDROID_DEVICE_PREFIX . $device]);
  $saved = $stmt->fetchColumn();
  $entry = $saved === false ? ($config['devices'][$device] ?? null) : json_decode($saved, true);
  return is_array($entry) && ($entry['enabled'] ?? true) === true ? $entry : [];
}

function pos_android_device_list(PDO $db, array $config): array {
  $devices = array_filter((array)($config['devices'] ?? []), 'is_array');
  $stmt = $db->prepare('SELECT `key`, value FROM settings WHERE LEFT(`key`,?)=?');
  $stmt->execute([strlen(POS_ANDROID_DEVICE_PREFIX), POS_ANDROID_DEVICE_PREFIX]);
  foreach ($stmt->fetchAll() as $row) {
    $device = substr($row['key'], strlen(POS_ANDROID_DEVICE_PREFIX));
    if (pos_android_uuid($device)) {
      $entry = json_decode($row['value'], true);
      $devices[$device] = is_array($entry) ? $entry : ['enabled' => false];
    }
  }
  ksort($devices);
  return $devices;
}
