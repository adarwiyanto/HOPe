<?php

function ensure_registration_recaptcha_log_table(): void {
  db()->exec("
    CREATE TABLE IF NOT EXISTS registration_recaptcha_errors (
      id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
      created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
      source VARCHAR(10) NOT NULL,
      reason VARCHAR(40) NOT NULL,
      details TEXT NOT NULL
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
  ");
}

function log_registration_recaptcha_error(string $source, array $diagnostic): void {
  try {
    $identifier = $_SERVER['REMOTE_ADDR'] ?? 'unknown';
    $scope = 'registration_recaptcha_log_' . $source;
    if (!rate_limit_check($scope, $identifier, 20, 300, 300)) {
      return;
    }
    rate_limit_record($scope, $identifier, 20, 300, 300);

    $reason = $diagnostic['reason'];
    unset($diagnostic['reason']);
    ensure_registration_recaptcha_log_table();
    $stmt = db()->prepare(
      'INSERT INTO registration_recaptcha_errors (source, reason, details) VALUES (?, ?, ?)'
    );
    $stmt->execute([$source, $reason, json_encode($diagnostic, JSON_THROW_ON_ERROR)]);
  } catch (Throwable $e) {
    error_log('Could not save customer registration reCAPTCHA diagnostic.');
  }
}
