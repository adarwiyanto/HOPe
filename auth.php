<?php
require_once __DIR__ . '/core/db.php';
require_once __DIR__ . '/core/functions.php';
require_once __DIR__ . '/core/security.php';
require_once __DIR__ . '/core/auth.php';
require_once __DIR__ . '/core/csrf.php';
require_once __DIR__ . '/core/customer_profile.php';
require_once __DIR__ . '/core/registration_recaptcha_log.php';

start_secure_session();
ensure_landing_order_tables();
ensure_customer_username_schema();
customer_bootstrap_from_cookie();

$redirectInternal = static function (?array $user): void {
  if (!$user) return;
  $id = (int)$user['id'];
  if (($user['role'] ?? '') === 'kasir' && has_menu_access($id, 'pos')) {
    redirect(base_url('pos/index.php'));
  }
  if (has_menu_access($id, 'dashboard')) redirect(base_url('admin/dashboard.php'));
  if (has_menu_access($id, 'pos')) redirect(base_url('pos/index.php'));
  if (has_menu_access($id, 'stock_opname')) redirect(base_url('admin/stock_opname.php'));
  redirect(base_url('profile.php'));
};

$internal = current_user();
if ($internal) {
  $redirectInternal($internal);
}
$customer = customer_current();
if ($customer) {
  redirect(base_url('customer.php'));
}

$err = '';
$ok = '';
$chooseAccount = false;
$username = '';
$activeTab = ($_GET['tab'] ?? 'login') === 'register' ? 'register' : 'login';

$recaptchaSiteKey = setting('recaptcha_site_key', '');
$recaptchaSecretKey = setting('recaptcha_secret_key', '');
$recaptchaConfigured = $recaptchaSiteKey !== '' && $recaptchaSecretKey !== '';

if ($_SERVER['REQUEST_METHOD'] === 'POST') {
  csrf_check();
  $action = $_POST['action'] ?? '';

  if ($action === 'register_recaptcha_error') {
    $reason = $_POST['reason'] ?? '';
    if (!in_array($reason, [
      'browser_script_load_failed', 'browser_script_not_ready',
      'browser_widget_render_failed', 'browser_widget_error', 'browser_token_expired',
    ], true)) {
      http_response_code(400);
      exit;
    }
    log_registration_recaptcha_error('browser', ['reason' => $reason]);
    http_response_code(204);
    exit;
  }

  try {
    if ($action === 'login') {
      $activeTab = 'login';
      $username = normalize_username((string)($_POST['username'] ?? ''));
      $password = (string)($_POST['password'] ?? '');
      if ($username === '' || $password === '') {
        throw new Exception('Username atau password salah.');
      }

      $rateId = $username . '|' . ($_SERVER['REMOTE_ADDR'] ?? 'unknown');
      if (!rate_limit_check('public_login', $rateId)) {
        throw new Exception('Terlalu banyak percobaan login. Silakan coba lagi nanti.');
      }

      $type = (string)($_POST['account_type'] ?? '');
      if (filter_var($username, FILTER_VALIDATE_EMAIL) && employee_email_exists($username) && customer_email_exists($username)) {
        if (!in_array($type, ['employee', 'customer'], true)) {
          if (login_attempt($username, $password, false, true) || customer_login_by_username($username, $password, true)) {
            $chooseAccount = true;
            throw new RuntimeException('Pilih jenis akun, lalu masukkan kembali password.');
          }
          rate_limit_record('public_login', $rateId);
          throw new RuntimeException('Username, email, atau password salah.');
        }
        $chooseAccount = true;
      } else {
        $type = '';
      }

      if ($type !== 'customer' && login_attempt($username, $password, ($_POST['remember_me'] ?? '') === '1')) {
        rate_limit_clear('public_login', $rateId);
        $redirectInternal(current_user());
      }

      if ($type !== 'employee' && customer_login_by_username($username, $password)) {
        rate_limit_clear('public_login', $rateId);
        redirect(base_url('customer.php'));
      }

      rate_limit_record('public_login', $rateId);
      throw new Exception('Username atau password salah.');
    }

    if ($action === 'confirm_register') {
      $activeTab = 'register';
      $data = confirm_customer_email_code('customer_registration', (string)($_POST['code'] ?? ''));
      customer_create_session(register_customer_profile($data, true));
      redirect(base_url('customer.php'));
    }

    if ($action === 'register') {
      $activeTab = 'register';
      $name = trim((string)($_POST['name'] ?? ''));
      $username = normalize_username((string)($_POST['username'] ?? ''));
      $email = strtolower(trim((string)($_POST['email'] ?? '')));
      $phone = trim((string)($_POST['phone'] ?? ''));
      $password = (string)($_POST['password'] ?? '');
      $password2 = (string)($_POST['password_confirm'] ?? '');
      $gender = trim((string)($_POST['gender'] ?? ''));
      $birthDate = trim((string)($_POST['birth_date'] ?? ''));

      validate_customer_email($email);
      if (strlen($password) < 6) {
        throw new Exception('Password minimal 6 karakter.');
      }
      if ($password !== $password2) {
        throw new Exception('Konfirmasi password tidak cocok.');
      }
      validate_customer_demographics($gender, $birthDate);

      if (!$recaptchaConfigured) {
        log_registration_recaptcha_error('server', [
          'reason' => $recaptchaSiteKey === '' ? 'missing_site_key' : 'missing_secret_key',
        ]);
        throw new Exception('reCAPTCHA belum diatur oleh admin.');
      }
      $recaptchaToken = $_POST['g-recaptcha-response'] ?? '';
      if (!verify_recaptcha_response(
        is_string($recaptchaToken) ? $recaptchaToken : '',
        $recaptchaSecretKey,
        $_SERVER['REMOTE_ADDR'] ?? '',
        '',
        0.0,
        $recaptchaDiagnostic
      )) {
        log_registration_recaptcha_error('server', $recaptchaDiagnostic);
        throw new Exception('Verifikasi reCAPTCHA gagal.');
      }

      unset($_SESSION['customer_registration']);
      $data = compact('name', 'username', 'email', 'phone', 'gender', 'birthDate');
      $data['hash'] = password_hash($password, PASSWORD_DEFAULT);
      $registered = register_customer_profile($data);
      if ($registered) {
        customer_create_session($registered);
        redirect(base_url('customer.php'));
      }
      send_customer_email_code('customer_registration', $email, $data);
      $ok = 'Masukkan kode verifikasi yang dikirim ke email Anda.';
    }
  } catch (Throwable $e) {
    $err = $e->getMessage();
  }
}

$customCss = setting('custom_css', '');
$loginBackground = theme_background_active_for('login');
$loginBackgroundIsVideo = ($loginBackground['file_type'] ?? 'image') === 'video';
$loginBackgroundImageUrl = $loginBackgroundIsVideo
  ? asset_url('assets/images/landing-bg.svg')
  : (string)($loginBackground['url'] ?? asset_url('assets/images/landing-bg.svg'));
$loginBackgroundVideoUrl = $loginBackgroundIsVideo
  ? (string)($loginBackground['url'] ?? asset_url('assets/videos/landing-bg.mp4'))
  : (string)($loginBackground['video_url'] ?? asset_url('assets/videos/landing-bg.mp4'));
$loginBackgroundVideoExt = strtolower((string)pathinfo((string)($loginBackground['file_path'] ?? ''), PATHINFO_EXTENSION));
$loginBackgroundVideoMime = $loginBackgroundVideoExt === 'webm' ? 'video/webm' : 'video/mp4';
?>
<!doctype html>
<html>
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width,initial-scale=1">
  <title>Masuk / Daftar</title>
  <link rel="icon" href="<?php echo e(favicon_url()); ?>">
  <link rel="stylesheet" href="<?php echo e(asset_url('assets/app.css')); ?>">
  <style><?php echo $customCss; ?></style>
</head>
<body class="page-has-premium-bg auth-page <?php echo $loginBackgroundIsVideo ? 'bg-mode-video' : 'bg-mode-image'; ?>">
  <div class="auth-background" aria-hidden="true">
    <div class="hero-image" style="background-image:url('<?php echo e($loginBackgroundImageUrl); ?>')"></div>
    <?php if ($loginBackgroundIsVideo && $loginBackgroundVideoUrl !== ''): ?>
    <video class="hero-video" autoplay muted loop playsinline preload="metadata" poster="<?php echo e(asset_url('assets/images/landing-bg.svg')); ?>">
      <source src="<?php echo e($loginBackgroundVideoUrl); ?>" type="<?php echo e($loginBackgroundVideoMime); ?>">
    </video>
    <?php endif; ?>
    <div class="hero-overlay"></div>
  </div>

  <div class="auth-page-content">
  <div class="auth-wrap">
    <div class="card">
      <a class="btn btn-light" href="<?php echo e(base_url('index.php')); ?>">← Kembali ke Landing</a>
      <h2 style="margin-bottom:6px">Masuk / Daftar</h2>
      <p style="margin-top:0;color:var(--muted)">Login untuk akun internal maupun customer. Daftar hanya untuk customer.</p>

      <?php if ($err): ?><div class="card" style="border-color:rgba(251,113,133,.35);background:rgba(251,113,133,.10)"><?php echo e($err); ?></div><?php endif; ?>
      <?php if ($ok): ?><div class="card" style="border-color:rgba(52,211,153,.35);background:rgba(52,211,153,.10)"><?php echo e($ok); ?></div><?php endif; ?>

      <div class="auth-tabs">
        <a class="auth-tab <?php echo $activeTab === 'login' ? 'active' : ''; ?>" href="<?php echo e(base_url('auth.php?tab=login')); ?>">Masuk</a>
        <a class="auth-tab <?php echo $activeTab === 'register' ? 'active' : ''; ?>" href="<?php echo e(base_url('auth.php?tab=register')); ?>">Daftar Customer</a>
      </div>

      <?php if ($activeTab === 'login'): ?>
        <form method="post">
          <input type="hidden" name="_csrf" value="<?php echo e(csrf_token()); ?>">
          <input type="hidden" name="action" value="login">
          <div class="row">
            <label>Username / Email
              <input name="username" autocomplete="username" value="<?php echo e($username); ?>" required>
            </label>
          </div>
          <div class="row">
            <label>Password</label>
            <input type="password" name="password" autocomplete="current-password" required>
          </div>
          <?php if ($chooseAccount): ?>
            <div class="row"><label>Jenis akun
              <select name="account_type" required>
                <option value="">Pilih jenis akun</option>
                <option value="employee">Pegawai</option>
                <option value="customer">Pelanggan</option>
              </select>
            </label></div>
          <?php endif; ?>
          <label class="checkbox-row"><input type="checkbox" name="remember_me" value="1"> Ingat login pegawai di perangkat pribadi</label>
          <button class="btn" type="submit" style="width:100%">Masuk</button>
        </form>
        <div style="margin-top:10px"><small><a href="<?php echo e(base_url('recovery.php')); ?>">Pemulihan akun pegawai</a></small></div>
      <?php else: ?>
        <?php if (!empty($_SESSION['customer_registration'])): ?>
          <form method="post">
            <input type="hidden" name="_csrf" value="<?php echo e(csrf_token()); ?>">
            <input type="hidden" name="action" value="confirm_register">
            <div class="row"><label>Kode verifikasi email <input name="code" inputmode="numeric" autocomplete="one-time-code" required></label></div>
            <button class="btn" type="submit">Verifikasi pendaftaran</button>
          </form>
        <?php endif; ?>
        <form method="post" class="customer-register">
          <input type="hidden" name="_csrf" value="<?php echo e(csrf_token()); ?>">
          <input type="hidden" name="action" value="register">
          <div class="auth-grid">
            <div class="row"><label>Nama</label><input name="name" required></div>
            <div class="row"><label>Username</label><input name="username" required></div>
            <div class="row"><label>Email</label><input name="email" type="email" required></div>
            <div class="row"><label>Nomor Telepon</label><input name="phone" type="tel" inputmode="tel" required></div>
            <div class="row"><label>Password</label><input name="password" type="password" minlength="6" required></div>
            <div class="row"><label>Konfirmasi Password</label><input name="password_confirm" type="password" minlength="6" required></div>
            <div class="row">
              <label>Jenis Kelamin</label>
              <select name="gender" required>
                <option value="">-- pilih --</option>
                <option value="male">Laki-laki</option>
                <option value="female">Perempuan</option>
                <option value="other">Lainnya</option>
              </select>
            </div>
            <div class="row"><label>Tanggal Lahir</label><input name="birth_date" type="date" required></div>
          </div>
          <?php if ($recaptchaConfigured): ?>
            <div id="recaptcha-register-widget" data-sitekey="<?php echo e($recaptchaSiteKey); ?>"></div>
            <div id="recaptcha-register-status" role="status" hidden></div>
          <?php else: ?>
            <div class="card" style="margin-top:12px;border-color:rgba(251,113,133,.35);background:rgba(251,113,133,.10)">reCAPTCHA belum disetting. Hubungi admin.</div>
          <?php endif; ?>
          <button class="btn" type="submit" style="margin-top:10px" <?php echo !$recaptchaConfigured ? 'disabled' : ''; ?>>Daftar Customer</button>
        </form>
      <?php endif; ?>
    </div>
  </div>

  </div>

  <?php if ($activeTab === 'register' && $recaptchaConfigured): ?>
    <script nonce="<?php echo e(csp_nonce()); ?>">
      (function () {
        const form = document.querySelector('.customer-register');
        const widget = document.getElementById('recaptcha-register-widget');
        const status = document.getElementById('recaptcha-register-status');
        if (!form || !widget || !status) return;
        let widgetId = null;
        let loadFailure = '';

        function showStatus(message) {
          status.textContent = message;
          status.hidden = message === '';
        }

        function reportFailure(reason) {
          const body = new URLSearchParams({
            action: 'register_recaptcha_error',
            _csrf: form.elements.namedItem('_csrf').value,
            reason: reason
          });
          fetch(form.action, { method: 'POST', body: body, keepalive: true }).catch(function () {});
        }

        function reportLoadFailure(reason) {
          loadFailure = reason;
          reportFailure(reason);
          showStatus('reCAPTCHA gagal dimuat. Muat ulang halaman dan coba lagi.');
        }

        window.renderCustomerRegistrationRecaptcha = function () {
          try {
            widgetId = window.grecaptcha.render(widget, {
              sitekey: widget.dataset.sitekey,
              size: widget.clientWidth < 304 ? 'compact' : 'normal',
              callback: function () { showStatus(''); },
              'expired-callback': function () {
                reportFailure('browser_token_expired');
                showStatus('Verifikasi kedaluwarsa. Centang kembali kotak “Saya bukan robot”.');
              },
              'error-callback': function () {
                reportFailure('browser_widget_error');
                showStatus('Verifikasi gagal. Periksa koneksi dan coba lagi.');
              }
            });
          } catch {
            reportLoadFailure('browser_widget_render_failed');
          }
        };

        form.addEventListener('submit', function (event) {
          if (widgetId === null) {
            event.preventDefault();
            if (!loadFailure) {
              reportFailure('browser_script_not_ready');
              showStatus('reCAPTCHA belum siap. Coba lagi.');
            }
          } else if (!window.grecaptcha.getResponse(widgetId)) {
            event.preventDefault();
            showStatus('Centang kotak “Saya bukan robot” sebelum mendaftar.');
          }
        });

        const script = document.createElement('script');
        script.src = 'https://www.google.com/recaptcha/api.js?onload=renderCustomerRegistrationRecaptcha&render=explicit&hl=id';
        script.async = true;
        script.addEventListener('error', function () {
          reportLoadFailure('browser_script_load_failed');
        });
        document.head.appendChild(script);
      })();
    </script>
  <?php endif; ?>
</body>
</html>
