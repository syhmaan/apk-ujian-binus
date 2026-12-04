package id.sch.smkkbinus.ujian;

import android.Manifest;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Rect;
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
import android.text.TextUtils;
import android.view.ActionMode;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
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

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends AppCompatActivity {

    private static final String ALLOWED_DOMAIN = "https://ujian.smkkbinus.sch.id";
    private static final String SECRET_UA = "SMKBINUS-EXAM-2026";
    private static final int APP_VERSION = 3; // Naikkan ke 4, 5, dst. tiap kali update keamanan APK

    private volatile String currentPinPengawas = "2026";
    private volatile boolean openedFromLink = false;
    private String currentStudentLabel = "PESERTA UJIAN";

    private FrameLayout rootContainer;
    private LinearLayout homeLayout;
    private LinearLayout examLayout;
    private LinearLayout lockLayout;
    private WebView webView;

    private TextView barStudentName;
    private TextView barSubInfo;
    private TextView lockStudentInfo;

    private boolean isExamActive = false;
    private boolean isLocked = false;
    private boolean isExitDialogShowing = false;
    private long ignoreFocusLossUntil = 0L;

    private Handler watchdogHandler;
    private ToneGenerator toneGenerator;
    private ClipboardManager clipboardManager;
    private boolean isClearingClipboard = false;

    private final ClipboardManager.OnPrimaryClipChangedListener clipListener = () -> {
        if (isExamActive && !isClearingClipboard) {
            clearClipboard();
        }
    };

    private final ActivityResultLauncher<ScanOptions> qrLauncher = registerForActivityResult(
            new ScanContract(),
            result -> {
                if (result.getContents() != null) {
                    String scanned = result.getContents().trim();
                    if (scanned.startsWith(ALLOWED_DOMAIN)) {
                        openedFromLink = false;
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

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            getWindow().setHideOverlayWindows(true);
        }

        setupClipboardProtection();
        buildUserInterface();
        setContentView(rootContainer);

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (isLocked) {
                    Toast.makeText(MainActivity.this, "Layar terkunci! Minta Pengawas memasukkan PIN.", Toast.LENGTH_SHORT).show();
                } else if (isExamActive) {
                    // Diabaikan: keluar hanya bisa melalui tombol Keluar di bar kuning atas
                } else {
                    finish();
                }
            }
        });

        startWatchdog();
        handleIncomingIntent(getIntent());
    }

    private void setupClipboardProtection() {
        try {
            clipboardManager = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboardManager != null) {
                clipboardManager.addPrimaryClipChangedListener(clipListener);
            }
        } catch (Exception ignored) {
        }
    }

    private void clearClipboard() {
        if (isClearingClipboard) return;
        try {
            isClearingClipboard = true;
            if (clipboardManager == null) {
                clipboardManager = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            }
            if (clipboardManager != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    clipboardManager.clearPrimaryClip();
                } else {
                    clipboardManager.setPrimaryClip(ClipData.newPlainText("", ""));
                }
            }
        } catch (Exception ignored) {
        } finally {
            isClearingClipboard = false;
        }
    }

    // Tutup otomatis bilah menu seleksi teks (Salin / Bagikan / Telusuri) jika muncul saat ujian
    @Override
    public void onActionModeStarted(ActionMode mode) {
        super.onActionModeStarted(mode);
        if (isExamActive && mode != null) {
            mode.finish();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingIntent(intent);
    }

    private void handleIncomingIntent(Intent intent) {
        if (intent == null) return;
        if (Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getData() != null) {
            if (isExamActive || isLocked) return;
            String url = intent.getData().toString().trim();
            if (url.startsWith(ALLOWED_DOMAIN)) {
                openedFromLink = true;
                startExamSession(url);
            }
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev != null && isExamActive && !isLocked && !isExitDialogShowing) {
            if ((ev.getFlags() & MotionEvent.FLAG_WINDOW_IS_OBSCURED) != 0) {
                triggerLockdown("Layar merah APK: Terdeteksi sentuhan melalui jendela mengambang.");
                return true;
            }
        }
        return super.dispatchTouchEvent(ev);
    }

    private void buildUserInterface() {
        rootContainer = new FrameLayout(this);
        rootContainer.setBackgroundColor(Color.parseColor("#060E24"));

        rootContainer.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                int w = right - left;
                int h = bottom - top;
                int exclWidth = (int) (48 * getResources().getDisplayMetrics().density);
                int exclHeight = Math.min(h / 2, (int) (200 * getResources().getDisplayMetrics().density));
                int topY = (h - exclHeight) / 2;

                List<Rect> rects = new ArrayList<>();
                rects.add(new Rect(0, topY, exclWidth, topY + exclHeight));
                rects.add(new Rect(w - exclWidth, topY, w, topY + exclHeight));
                v.setSystemGestureExclusionRects(rects);
            }
        });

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
        desc.setText("Pastikan fitur belah layar (split-screen) dan aplikasi mengambang dalam keadaan mati sebelum memulai ujian.");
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

        // ==================== 2. LAYAR UJIAN (BAR KUNING CERAH + WEBVIEW) ====================
        examLayout = new LinearLayout(this);
        examLayout.setOrientation(LinearLayout.VERTICAL);
        examLayout.setVisibility(View.GONE);

        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(Color.parseColor("#FACC15"));
        topBar.setPadding(36, 22, 28, 22);

        LinearLayout infoCol = new LinearLayout(this);
        infoCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams infoParams = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        infoParams.setMargins(0, 0, 16, 0);
        infoCol.setLayoutParams(infoParams);

        barStudentName = new TextView(this);
        barStudentName.setText("ISI IDENTITAS PESERTA");
        barStudentName.setTextColor(Color.parseColor("#090D16"));
        barStudentName.setTextSize(16f);
        barStudentName.setTypeface(null, Typeface.BOLD);
        barStudentName.setSingleLine(true);
        barStudentName.setEllipsize(TextUtils.TruncateAt.END);
        infoCol.addView(barStudentName);

        barSubInfo = new TextView(this);
        barSubInfo.setText("SMK BINUS • MODE UJIAN TERKUNCI");
        barSubInfo.setTextColor(Color.parseColor("#1E293B"));
        barSubInfo.setTextSize(11f);
        barSubInfo.setTypeface(null, Typeface.BOLD);
        barSubInfo.setSingleLine(true);
        barSubInfo.setEllipsize(TextUtils.TruncateAt.END);
        infoCol.addView(barSubInfo);

        topBar.addView(infoCol);

        Button btnExit = new Button(this);
        btnExit.setText("Keluar");
        btnExit.setTextColor(Color.parseColor("#FACC15"));
        btnExit.setTextSize(12f);
        btnExit.setTypeface(null, Typeface.BOLD);
        btnExit.setPadding(28, 12, 28, 12);
        GradientDrawable exitBg = new GradientDrawable();
        exitBg.setColor(Color.parseColor("#090D16"));
        exitBg.setCornerRadius(18f);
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

        lockStudentInfo = new TextView(this);
        lockStudentInfo.setText("PESERTA UJIAN");
        lockStudentInfo.setTextColor(Color.parseColor("#FACC15"));
        lockStudentInfo.setTextSize(15f);
        lockStudentInfo.setTypeface(null, Typeface.BOLD);
        lockStudentInfo.setGravity(Gravity.CENTER);
        lockStudentInfo.setPadding(0, 16, 0, 8);
        lockLayout.addView(lockStudentInfo);

        TextView lockDesc = new TextView(this);
        lockDesc.setText("1. Tutup / seret ke tanda X jika masih ada jendela mengambang di layar.\n2. Panggil Pengawas Ruang untuk memasukkan PIN:");
        lockDesc.setTextColor(Color.parseColor("#FECACA"));
        lockDesc.setTextSize(13.5f);
        lockDesc.setGravity(Gravity.CENTER);
        lockDesc.setPadding(0, 12, 0, 32);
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
            if (!currentPinPengawas.equals(inputPin.getText().toString().trim())) {
                Toast.makeText(this, "PIN Pengawas Salah!", Toast.LENGTH_SHORT).show();
                return;
            }

            inputPin.setText("");
            hideKeyboard(inputPin);
            unlockScreen();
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

        // Matikan tekan-tahan (long-press) agar blok seleksi & salin teks tidak muncul
        webView.setLongClickable(false);
        webView.setOnLongClickListener(v -> true);
        webView.setHapticFeedbackEnabled(false);

        webView.addJavascriptInterface(new ExamBridge(), "AndroidExam");

        CookieManager.getInstance().setAcceptCookie(true);

        webView.setWebChromeClient(new WebChromeClient());
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                String host = uri.getHost() != null ? uri.getHost().toLowerCase() : "";

                if (host.contains("accounts.google.com")) {
                    Toast.makeText(MainActivity.this, "Fitur ganti akun dinonaktifkan selama ujian!", Toast.LENGTH_SHORT).show();
                    return true;
                }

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

        @JavascriptInterface
        public int getAppVersion() {
            return APP_VERSION;
        }

        @JavascriptInterface
        public boolean isOpenedFromLink() {
            return openedFromLink;
        }

        @JavascriptInterface
        public void rejectLinkMode() {
            runOnUiThread(() -> {
                isExamActive = false;
                isLocked = false;
                openedFromLink = false;
                setAppBrightness(-1.0f);
                disableImmersiveMode();
                try {
                    stopLockTask();
                } catch (Exception ignored) {
                }
                webView.loadUrl("about:blank");
                examLayout.setVisibility(View.GONE);
                lockLayout.setVisibility(View.GONE);
                homeLayout.setVisibility(View.VISIBLE);
                Toast.makeText(MainActivity.this, "Mode Ujian Resmi aktif! Wajib Scan QR Code langsung dari aplikasi ini.", Toast.LENGTH_LONG).show();
            });
        }

        @JavascriptInterface
        public void setExamInfo(String nama, String kelas, String mapel) {
            runOnUiThread(() -> {
                String cleanNama = (nama != null && !nama.trim().isEmpty()) ? nama.trim().toUpperCase() : "PESERTA";
                String cleanKelas = (kelas != null && !kelas.trim().isEmpty()) ? kelas.trim().toUpperCase() : "";
                String cleanMapel = (mapel != null && !mapel.trim().isEmpty()) ? mapel.trim().toUpperCase() : "UJIAN";

                currentStudentLabel = cleanKelas.isEmpty() ? cleanNama : (cleanNama + " • " + cleanKelas);
                barStudentName.setText(currentStudentLabel);
                barSubInfo.setText("SMK BINUS • " + cleanMapel);
                lockStudentInfo.setText(currentStudentLabel);
            });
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
        barStudentName.setText("ISI IDENTITAS PESERTA");
        barSubInfo.setText("SMK BINUS • MODE UJIAN TERKUNCI");
        currentStudentLabel = "PESERTA UJIAN";
        lockStudentInfo.setText(currentStudentLabel);

        homeLayout.setVisibility(View.GONE);
        examLayout.setVisibility(View.VISIBLE);
        isExamActive = true;
        isLocked = false;
        isExitDialogShowing = false;
        ignoreFocusLossUntil = System.currentTimeMillis() + 3000L;

        clearClipboard();
        setAppBrightness(0.65f);
        enableImmersiveMode();

        try {
            startLockTask();
        } catch (Exception ignored) {
        }

        webView.loadUrl(url);
    }

    private void enableImmersiveMode() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowInsetsController controller = getWindow().getInsetsController();
                if (controller != null) {
                    controller.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                    controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                }
            } else {
                getWindow().getDecorView().setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                                | View.SYSTEM_UI_FLAG_FULLSCREEN
                );
            }
        } catch (Exception ignored) {
        }
    }

    private void disableImmersiveMode() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowInsetsController controller = getWindow().getInsetsController();
                if (controller != null) {
                    controller.show(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                }
            } else {
                getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
            }
        } catch (Exception ignored) {
        }
    }

    private void setAppBrightness(float brightness) {
        try {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.screenBrightness = brightness;
            getWindow().setAttributes(lp);
        } catch (Exception ignored) {
        }
    }

    private void hideKeyboard(View view) {
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null && view != null) {
                imm.hideSoftInputFromWindow(view.getWindowToken(), 0);
            }
        } catch (Exception ignored) {
        }
    }

    private void startWatchdog() {
        watchdogHandler = new Handler(Looper.getMainLooper());
        Runnable checkTask = new Runnable() {
            @Override
            public void run() {
                boolean canCheckFocus = System.currentTimeMillis() > ignoreFocusLossUntil;
                if (isExamActive && !isLocked && !isExitDialogShowing && canCheckFocus) {
                    if (!hasWindowFocus()) {
                        triggerLockdown("Layar merah APK: Keluar layar atau menyentuh aplikasi mengambang.");
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInMultiWindowMode()) {
                        triggerLockdown("Layar merah APK: Terdeteksi mode belah layar (Split-Screen).");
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
        if (hasFocus && isExamActive) {
            enableImmersiveMode();
            clearClipboard();
        }
        boolean canCheckFocus = System.currentTimeMillis() > ignoreFocusLossUntil;
        if (isExamActive && !isLocked && !isExitDialogShowing && canCheckFocus && !hasFocus) {
            triggerLockdown("Layar merah APK: Keluar layar atau menyentuh aplikasi mengambang.");
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        boolean canCheckFocus = System.currentTimeMillis() > ignoreFocusLossUntil;
        if (isExamActive && !isLocked && !isExitDialogShowing && canCheckFocus) {
            triggerLockdown("Layar merah APK: Menekan tombol Home atau menggeser keluar layar.");
            bringExamToFront();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (isExamActive && !isLocked) {
            triggerLockdown("Layar merah APK: Meninggalkan aplikasi ujian.");
            bringExamToFront();
        }
    }

    private void bringExamToFront() {
        try {
            ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                am.moveTaskToFront(getTaskId(), 0);
            }
        } catch (Exception ignored) {
        }
    }

    private void sendLogToSheet(String reason) {
        if (webView != null) {
            String safeReason = reason.replace("'", "\\'");
            webView.post(() -> webView.evaluateJavascript(
                    "if(typeof sendViolationLog==='function'){sendViolationLog('" + safeReason + "');}",
                    null
            ));
        }
    }

    private void triggerLockdown(String reason) {
        if (isLocked) return;
        isLocked = true;
        lockLayout.setVisibility(View.VISIBLE);
        playAlarmBeep();
        sendLogToSheet(reason);
    }

    private void unlockScreen() {
        ignoreFocusLossUntil = System.currentTimeMillis() + 2500L;
        isLocked = false;
        lockLayout.setVisibility(View.GONE);
        enableImmersiveMode();
        clearClipboard();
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

        String warningMessage =
                "Identitas & ID Perangkat HP Anda tercatat di server pengawas:\n" +
                currentStudentLabel + "\n\n" +
                "1. Pastikan Anda SUDAH menekan tombol KIRIM (Submit) di bagian paling bawah soal.\n" +
                "2. Jika Anda terus keluar-masuk sesi ujian, sistem mendeteksi log aktivitas keluar-masuk tidak normal pada perangkat Anda.\n" +
                "3. SANKSI SISTEM: Apabila terdeteksi aktivitas keluar-masuk tidak normal, otomatis sistem membuat nilai ujian Anda menjadi 0 (NOL) di rekap nilai guru dan panitia.\n\n" +
                "Apakah Anda yakin sudah menekan KIRIM dan ingin keluar sekarang?";

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("PERINGATAN SISTEM KEAMANAN UJIAN!")
                .setMessage(warningMessage)
                .setPositiveButton("Ya, Keluar", (d, which) -> {
                    sendLogToSheet("Menekan tombol Keluar Ujian.");
                    clearClipboard();

                    isExitDialogShowing = false;
                    isExamActive = false;
                    isLocked = false;
                    openedFromLink = false;
                    setAppBrightness(-1.0f);
                    disableImmersiveMode();
                    try {
                        stopLockTask();
                    } catch (Exception ignored) {
                    }
                    examLayout.setVisibility(View.GONE);
                    lockLayout.setVisibility(View.GONE);
                    homeLayout.setVisibility(View.VISIBLE);

                    // Beri jeda 800ms sebelum mengosongkan WebView agar pengiriman log keluar selesai terkirim
                    new Handler(Looper.getMainLooper()).postDelayed(() -> {
                        if (!isExamActive && webView != null) {
                            webView.loadUrl("about:blank");
                        }
                    }, 800);
                })
                .setNegativeButton("Batal", (d, which) -> {
                    isExitDialogShowing = false;
                    enableImmersiveMode();
                })
                .setOnDismissListener(d -> {
                    isExitDialogShowing = false;
                    if (isExamActive) enableImmersiveMode();
                })
                .create();

        dialog.show();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try {
            if (clipboardManager != null) {
                clipboardManager.removePrimaryClipChangedListener(clipListener);
            }
        } catch (Exception ignored) {
        }
        if (watchdogHandler != null) {
            watchdogHandler.removeCallbacksAndMessages(null);
        }
        if (toneGenerator != null) {
            toneGenerator.release();
        }
    }
}
