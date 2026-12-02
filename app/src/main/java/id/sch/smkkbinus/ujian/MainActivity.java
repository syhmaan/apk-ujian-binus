package id.sch.smkkbinus.ujian;

import android.Manifest;
import android.app.AlertDialog;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.journeyapps.barcodescanner.ScanContract;
import com.journeyapps.barcodescanner.ScanOptions;

public class MainActivity extends AppCompatActivity {

    private static final String ALLOWED_DOMAIN = "https://ujian.smkkbinus.sch.id";
    private static final String SECRET_UA = "SMKBINUS-EXAM-2026";

    // PIN bawaan sebelum terhubung ke server (otomatis tertimpa PIN dari Apps Script saat QR dipindai)
    private String currentPinPengawas = "2026";

    private FrameLayout rootContainer;
    private LinearLayout homeLayout;
    private LinearLayout examLayout;
    private LinearLayout lockLayout;
    private WebView webView;

    private boolean isExamActive = false;
    private boolean isLocked = false;
    private boolean isExitDialogShowing = false;
    private Handler watchdogHandler;
    private ToneGenerator toneGenerator;

    private final ActivityResultLauncher<ScanOptions> qrLauncher = registerForActivityResult(
            new ScanContract(),
            result -> {
                if (result.getContents() != null) {
                    String scanned = result.getContents().trim();
                    if (scanned.startsWith(ALLOWED_DOMAIN)) {
                        startExamSession(scanned);
                    } else {
                        Toast.makeText(this, "QR Code ditolak! Gunakan barcode resmi ujian SMK BINUS.", Toast.LENGTH_LONG).show();
                    }
                }
            }
    );

    private final ActivityResultLauncher<String> cameraPermLauncher = registerForActivityResult(
            new ActivityResultContracts.RequestPermission(),
            isGranted -> {
                if (isGranted) {
                    openScanner();
                } else {
                    Toast.makeText(this, "Izin kamera wajib diaktifkan untuk memindai QR ujian.", Toast.LENGTH_LONG).show();
                }
            }
    );

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // Blokir screenshot, rekam layar, dan jendela mengambang (Floatee dll.)
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            getWindow().setHideOverlayWindows(true);
        }

        buildUserInterface();
        setContentView(rootContainer);

        // Tombol Back memunculkan konfirmasi keluar (tanpa PIN jika bukan pelanggaran)
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (isLocked) {
                    Toast.makeText(MainActivity.this, "Layar terkunci! Minta Pengawas memasukkan PIN.", Toast.LENGTH_SHORT).show();
                } else if (isExamActive) {
                    showExitConfirmDialog();
                } else {
                    finish();
                }
            }
        });

        startWatchdog();
    }

    private void buildUserInterface() {
        rootContainer = new FrameLayout(this);
        rootContainer.setBackgroundColor(Color.parseColor("#060E24"));

        // ==================== 1. LAYAR UTAMA (SCAN QR) ====================
        homeLayout = new LinearLayout(this);
        homeLayout.setOrientation(LinearLayout.VERTICAL);
        homeLayout.setGravity(Gravity.CENTER);
        homeLayout.setPadding(64, 64, 64, 64);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(56, 64, 56, 64);
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(Color.parseColor("#0D1B3E"));
        cardBg.setCornerRadius(42f);
        cardBg.setStroke(3, Color.parseColor("#4DFACC15"));
        card.setBackground(cardBg);

        TextView badge = new TextView(this);
        badge.setText("SISTEM UJIAN TERPROTEKSI");
        badge.setTextColor(Color.parseColor("#FACC15"));
        badge.setTextSize(11f);
        badge.setTypeface(null, Typeface.BOLD);
        badge.setGravity(Gravity.CENTER);
        card.addView(badge);

        TextView title = new TextView(this);
        title.setText("SMK Kesehatan\nBakti Nusantara");
        title.setTextColor(Color.WHITE);
        title.setTextSize(22f);
        title.setTypeface(null, Typeface.BOLD);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, 16, 0, 24);
        card.addView(title);

        TextView desc = new TextView(this);
        desc.setText("Pastikan fitur belah layar (split-screen) dan aplikasi mengambang dalam keadaan mati sebelum memindai QR Code.");
        desc.setTextColor(Color.parseColor("#CBD5E1"));
        desc.setTextSize(13f);
        desc.setGravity(Gravity.CENTER);
        desc.setPadding(0, 0, 0, 48);
        card.addView(desc);

        Button btnScan = new Button(this);
        btnScan.setText("SCAN QR CODE UJIAN");
        btnScan.setTextColor(Color.parseColor("#081229"));
        btnScan.setTextSize(14f);
        btnScan.setTypeface(null, Typeface.BOLD);
        btnScan.setPadding(48, 36, 48, 36);
        GradientDrawable btnBg = new GradientDrawable();
        btnBg.setColor(Color.parseColor("#FACC15"));
        btnBg.setCornerRadius(28f);
        btnScan.setBackground(btnBg);
        btnScan.setOnClickListener(v -> checkSecurityAndScan());
        card.addView(btnScan);

        homeLayout.addView(card);
        rootContainer.addView(homeLayout);

        // ==================== 2. LAYAR UJIAN (WEBVIEW) ====================
        examLayout = new LinearLayout(this);
        examLayout.setOrientation(LinearLayout.VERTICAL);
        examLayout.setVisibility(View.GONE);

        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(Color.parseColor("#081330"));
        topBar.setPadding(32, 18, 32, 18);

        TextView barTitle = new TextView(this);
        barTitle.setText("SMK BINUS • MODE UJIAN AKTIF");
        barTitle.setTextColor(Color.parseColor("#FACC15"));
        barTitle.setTextSize(12f);
        barTitle.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        barTitle.setLayoutParams(titleParams);
        topBar.addView(barTitle);

        Button btnExit = new Button(this);
        btnExit.setText("Keluar Ujian");
        btnExit.setTextColor(Color.WHITE);
        btnExit.setTextSize(11f);
        btnExit.setPadding(24, 8, 24, 8);
        GradientDrawable exitBg = new GradientDrawable();
        exitBg.setColor(Color.parseColor("#1E293B"));
        exitBg.setCornerRadius(16f);
        btnExit.setBackground(exitBg);
        btnExit.setOnClickListener(v -> showExitConfirmDialog());
        topBar.addView(btnExit);

        examLayout.addView(topBar);

        webView = new WebView(this);
        webView.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT
        ));
        configureWebView();
        examLayout.addView(webView);
        rootContainer.addView(examLayout);

        // ==================== 3. LAYAR KUNCI PELANGGARAN (WAJIB PIN) ====================
        lockLayout = new LinearLayout(this);
        lockLayout.setOrientation(LinearLayout.VERTICAL);
        lockLayout.setGravity(Gravity.CENTER);
        lockLayout.setBackgroundColor(Color.parseColor("#991B1B"));
        lockLayout.setPadding(64, 64, 64, 64);
        lockLayout.setVisibility(View.GONE);

        TextView lockTitle = new TextView(this);
        lockTitle.setText("LAYAR UJIAN TERKUNCI!");
        lockTitle.setTextColor(Color.WHITE);
        lockTitle.setTextSize(22f);
        lockTitle.setTypeface(null, Typeface.BOLD);
        lockTitle.setGravity(Gravity.CENTER);
        lockLayout.addView(lockTitle);

        TextView lockDesc = new TextView(this);
        lockDesc.setText("Terdeteksi meninggalkan layar ujian atau menyentuh jendela aplikasi lain.\n\nPanggil Pengawas Ruang untuk memasukkan PIN:");
        lockDesc.setTextColor(Color.parseColor("#FECACA"));
        lockDesc.setTextSize(14f);
        lockDesc.setGravity(Gravity.CENTER);
        lockDesc.setPadding(0, 24, 0, 36);
        lockLayout.addView(lockDesc);

        EditText inputPin = new EditText(this);
        inputPin.setHint("PIN Pengawas");
        inputPin.setHintTextColor(Color.GRAY);
        inputPin.setTextColor(Color.WHITE);
        inputPin.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        inputPin.setGravity(Gravity.CENTER);
        inputPin.setPadding(32, 28, 32, 28);
        GradientDrawable pinBg = new GradientDrawable();
        pinBg.setColor(Color.parseColor("#0F172A"));
        pinBg.setCornerRadius(20f);
        inputPin.setBackground(pinBg);
        lockLayout.addView(inputPin);

        Button btnUnlock = new Button(this);
        btnUnlock.setText("BUKA KUNCI");
        btnUnlock.setTextColor(Color.parseColor("#081229"));
        btnUnlock.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams unlockParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        unlockParams.setMargins(0, 24, 0, 0);
        btnUnlock.setLayoutParams(unlockParams);
        btnUnlock.setBackground(btnBg);
        btnUnlock.setOnClickListener(v -> {
            if (currentPinPengawas.equals(inputPin.getText().toString().trim())) {
                inputPin.setText("");
                unlockScreen();
            } else {
                Toast.makeText(this, "PIN Pengawas Salah!", Toast.LENGTH_SHORT).show();
            }
        });
        lockLayout.addView(btnUnlock);

        rootContainer.addView(lockLayout);
    }

    private void configureWebView() {
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setSupportMultipleWindows(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setUserAgentString(settings.getUserAgentString() + " " + SECRET_UA);

        // Jembatan penerima PIN terbaru dari Apps Script
        webView.addJavascriptInterface(new ExamBridge(), "AndroidExam");

        CookieManager.getInstance().setAcceptCookie(true);

        webView.setWebChromeClient(new WebChromeClient());
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                String host = uri.getHost() != null ? uri.getHost().toLowerCase() : "";

                // Blokir klik "Ganti akun" pada Google Form
                if (host.contains("accounts.google.com")) {
                    Toast.makeText(MainActivity.this, "Fitur ganti akun dinonaktifkan selama ujian!", Toast.LENGTH_SHORT).show();
                    return true;
                }

                // Izinkan hanya domain ujian sekolah & Google Form
                if (host.endsWith("smkkbinus.sch.id") ||
                        host.endsWith("google.com") ||
                        host.endsWith("googleapis.com") ||
                        host.endsWith("gstatic.com") ||
                        host.endsWith("googleusercontent.com") ||
                        host.equals("forms.gle")) {
                    return false;
                }

                Toast.makeText(MainActivity.this, "Tautan eksternal diblokir!", Toast.LENGTH_SHORT).show();
                return true;
            }
        });
    }

    private class ExamBridge {
        @JavascriptInterface
        public void setPin(String newPin) {
            if (newPin != null && !newPin.trim().isEmpty()) {
                currentPinPengawas = newPin.trim();
            }
        }
    }

    private void checkSecurityAndScan() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInMultiWindowMode()) {
            Toast.makeText(this, "Matikan mode Belah Layar (Split-Screen) terlebih dahulu!", Toast.LENGTH_LONG).show();
            return;
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            openScanner();
        } else {
            cameraPermLauncher.launch(Manifest.permission.CAMERA);
        }
    }

    private void openScanner() {
        ScanOptions options = new ScanOptions();
        options.setPrompt("Arahkan kamera ke QR Code Ujian di meja");
        options.setBeepEnabled(true);
        options.setOrientationLocked(true);
        qrLauncher.launch(options);
    }

    private void startExamSession(String url) {
        homeLayout.setVisibility(View.GONE);
        examLayout.setVisibility(View.VISIBLE);
        isExamActive = true;
        isLocked = false;
        isExitDialogShowing = false;

        try {
            startLockTask();
        } catch (Exception ignored) {
        }

        webView.loadUrl(url);
    }

    private void startWatchdog() {
        watchdogHandler = new Handler(Looper.getMainLooper());
        Runnable checkTask = new Runnable() {
            @Override
            public void run() {
                if (isExamActive && !isLocked && !isExitDialogShowing) {
                    if (!hasWindowFocus()) {
                        triggerLockdown();
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInMultiWindowMode()) {
                        triggerLockdown();
                    }
                }
                if (isLocked) {
                    playAlarmBeep();
                }
                watchdogHandler.postDelayed(this, 800);
            }
        };
        watchdogHandler.postDelayed(checkTask, 800);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (isExamActive && !isLocked && !isExitDialogShowing && !hasFocus) {
            triggerLockdown();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (isExamActive && !isLocked) {
            triggerLockdown();
        }
    }

    private void triggerLockdown() {
        isLocked = true;
        lockLayout.setVisibility(View.VISIBLE);
        playAlarmBeep();
    }

    private void unlockScreen() {
        isLocked = false;
        lockLayout.setVisibility(View.GONE);
        if (toneGenerator != null) {
            toneGenerator.stopTone();
        }
    }

    private void playAlarmBeep() {
        try {
            if (toneGenerator == null) {
                toneGenerator = new ToneGenerator(AudioManager.STREAM_ALARM, 100);
            }
            toneGenerator.startTone(ToneGenerator.TONE_CDMA_EMERGENCY_RINGBACK, 450);
        } catch (Exception ignored) {
        }
    }

    private void showExitConfirmDialog() {
        if (isExitDialogShowing) return;
        isExitDialogShowing = true;

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Keluar dari Ujian?")
                .setMessage("Pastikan Anda sudah menekan tombol KIRIM di bagian bawah Google Form.\n\nJika keluar sekarang, sesi soal ini akan ditutup.")
                .setPositiveButton("Ya, Keluar", (d, which) -> {
                    isExitDialogShowing = false;
                    isExamActive = false;
                    isLocked = false;
                    try {
                        stopLockTask();
                    } catch (Exception ignored) {
                    }
                    webView.loadUrl("about:blank");
                    examLayout.setVisibility(View.GONE);
                    lockLayout.setVisibility(View.GONE);
                    homeLayout.setVisibility(View.VISIBLE);
                })
                .setNegativeButton("Batal", (d, which) -> isExitDialogShowing = false)
                .setOnDismissListener(d -> isExitDialogShowing = false)
                .create();

        dialog.show();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (watchdogHandler != null) {
            watchdogHandler.removeCallbacksAndMessages(null);
        }
        if (toneGenerator != null) {
            toneGenerator.release();
        }
    }
}
