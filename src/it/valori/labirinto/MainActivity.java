package it.valori.labirinto;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.view.Display;
import android.view.DisplayCutout;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

/** Il gioco è la pagina in assets/index.html; qui ci sono la finestra a tutto schermo e gli aggiornamenti (unico uso della rete: GitHub). */
public class MainActivity extends Activity {
    private WebView web;
    private UpdateFlow flow;
    private volatile boolean resumed;
    /** Pagina da aprire dopo un tocco sulla notifica ("upd"), una volta sola. */
    private volatile String opened;

    /** Quello che la pagina può chiedere all'app. Gli indirizzi li decide sempre l'app, mai la pagina. */
    private final class Bridge {
        @JavascriptInterface public String state(String lang) {
            return flow.json(System.currentTimeMillis(), "it".equals(lang) ? "it" : "en", Installer.json(), notifyState());
        }
        /** Vibrazione breve: scarabeo mangiato, colpo preso. */
        @JavascriptInterface public void buzz(int ms) {
            try {
                Vibrator v = getSystemService(Vibrator.class);
                if (v != null && resumed) v.vibrate(VibrationEffect.createOneShot(Math.max(1, Math.min(300, ms)), VibrationEffect.DEFAULT_AMPLITUDE));
            } catch (RuntimeException e) {
                // telefono senza vibrazione
            }
        }
        @JavascriptInterface public String opened() { String o = opened; opened = null; return o == null ? "" : o; }
        /** Tocco su "Notifiche": accende o spegne; se le blocca Android, chiede il permesso o apre le sue impostazioni. */
        @JavascriptInterface public void notifications() { ui(new Runnable() { @Override public void run() { toggleNotifications(); } }); }
        /** I gesti li legge Android (vedi swipes): la pagina non deve contarli due volte. */
        @JavascriptInterface public boolean swipe() { return true; }
        @JavascriptInterface public void fps(final int n) { ui(new Runnable() { @Override public void run() { refreshRate(n); } }); }
        /** Verso dello schermo: 0 segue il telefono, 1 verticale, 2 orizzontale. Resta anche per il prossimo avvio. */
        @JavascriptInterface public void turn(final int n) {
            getSharedPreferences("gioco", MODE_PRIVATE).edit().putInt("turn", n).apply();
            ui(new Runnable() { @Override public void run() { orient(n); } });
        }
        /** Tasto Esci: chiude il gioco e lo toglie dalle app recenti. */
        @JavascriptInterface public void exit() { ui(new Runnable() { @Override public void run() { finishAndRemoveTask(); } }); }
        /** Copia di record e scelte nelle preferenze dell'app: la memoria della pagina si scrive su disco con qualche secondo di ritardo. */
        @JavascriptInterface public String load() { return getSharedPreferences("gioco", MODE_PRIVATE).getString("mem", ""); }
        @JavascriptInterface public void save(String m) { if (m != null && m.length() < 20000) getSharedPreferences("gioco", MODE_PRIVATE).edit().putString("mem", m).apply(); }
        @JavascriptInterface public void check() { MainActivity.this.check(true); }
        @JavascriptInterface public void setAuto(boolean on) { flow.setAuto(on); Updates.sync(MainActivity.this); }
        @JavascriptInterface public void later() { flow.later(flow.latest(), System.currentTimeMillis()); }
        @JavascriptInterface public void download() { Installer.start(MainActivity.this, flow.latest(), flow.apk(), flow.size()); }
        @JavascriptInterface public void cancel() { Installer.cancel(MainActivity.this); }
        @JavascriptInterface public void install() { ui(new Runnable() { @Override public void run() { Installer.install(MainActivity.this); } }); }
        @JavascriptInterface public void settings() { ui(new Runnable() { @Override public void run() { Installer.openSettings(MainActivity.this); } }); }
        @JavascriptInterface public void page() {
            ui(new Runnable() { @Override public void run() {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(flow.page())));
                } catch (RuntimeException e) {
                    // nessun browser sul telefono
                }
            } });
        }
    }

    private String notifyState() { return !Updates.wanted(this) ? "off" : Updates.allowed(this) ? "on" : "blocked"; }

    private void setNotify(boolean on) {
        Updates.prefs(this).edit().putBoolean("notify", on).apply();
        Updates.sync(this);
        refresh();
    }

    private void toggleNotifications() {
        String s = notifyState();
        if (s.equals("on")) { setNotify(false); return; }
        setNotify(true);
        if (Updates.allowed(this)) return;
        if (Build.VERSION.SDK_INT >= 33 && (!Updates.prefs(this).getBoolean("asked", false) || shouldShowRequestPermissionRationale(PERMISSION))) { ask(); return; }
        try {
            startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
        } catch (RuntimeException e) {
            // schermata non disponibile
        }
    }

    private static final String PERMISSION = "android.permission.POST_NOTIFICATIONS";

    /** Android 13 e successivi: senza questo permesso le notifiche non compaiono. */
    private void ask() {
        Updates.prefs(this).edit().putBoolean("asked", true).apply();
        requestPermissions(new String[]{PERMISSION}, 1);
    }

    @Override public void onRequestPermissionsResult(int code, String[] names, int[] results) {
        super.onRequestPermissionsResult(code, names, results);
        refresh();
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        opened = i.getStringExtra(Updates.EXTRA);
        if (opened != null) web.evaluateJavascript("window.apri && window.apri()", null);
    }

    /** Automatico rispetta il blocco della rotazione di Android; le altre due scelte valgono anche col blocco attivo. */
    private void orient(int n) {
        setRequestedOrientation(n == 1 ? ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT : n == 2 ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE : ActivityInfo.SCREEN_ORIENTATION_FULL_USER);
    }

    private void ui(Runnable r) { runOnUiThread(r); }

    private final Installer.Listener installs = new Installer.Listener() {
        @Override public void changed(boolean full) { refresh(); }
        @Override public void launch() {
            ui(new Runnable() { @Override public void run() { if (resumed) Installer.install(MainActivity.this); } });
        }
    };

    private void refresh() {
        ui(new Runnable() { @Override public void run() { if (!isDestroyed()) web.evaluateJavascript("window.aggiorna && window.aggiorna()", null); } });
    }

    private void check(final boolean manual) {
        if (!flow.begin(manual, System.currentTimeMillis())) return;
        refresh();
        new Thread("update-check") {
            @Override public void run() {
                ReleaseInfo r = null;
                String why = null;
                try {
                    r = UpdateChecker.fetch();
                } catch (Exception e) {
                    why = UpdateChecker.reason(e);
                }
                flow.finish(r, manual, System.currentTimeMillis(), why);
                refresh();
            }
        }.start();
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        orient(getSharedPreferences("gioco", MODE_PRIVATE).getInt("turn", 0));
        flow = Updates.flow(this);
        opened = getIntent().getStringExtra(Updates.EXTRA);
        if (state != null) opened = null;
        Installer.cleanup(this);
        Installer.setListener(installs);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams p = getWindow().getAttributes();
            p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(p);
        }
        web = new WebView(this);
        web.setBackgroundColor(0xff14122b);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);   // record e scelte restano sul telefono
        s.setTextZoom(100);
        web.addJavascriptInterface(new Bridge(), "app");
        swipes();
        web.setWebViewClient(new WebViewClient() {   // la finestra mostra solo il gioco
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest q) { return true; }
        });
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xff14122b);
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        // il contenuto resta fuori dal foro della fotocamera
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets in) {
                DisplayCutout c = Build.VERSION.SDK_INT >= 28 ? in.getDisplayCutout() : null;
                if (c == null) v.setPadding(0, 0, 0, 0);
                else v.setPadding(c.getSafeInsetLeft(), c.getSafeInsetTop(), c.getSafeInsetRight(), c.getSafeInsetBottom());
                return in;
            }
        });
        setContentView(root);
        fullscreen();
        web.loadUrl("file:///android_asset/index.html");
    }

    /**
     * Legge i gesti direttamente dallo schermo: la pagina riceve i movimenti solo dopo i primi millimetri, qui bastano 7 dp.
     * Direzioni: 0 destra, 1 giù, 2 sinistra, 3 su. Il tocco arriva comunque anche alla pagina, che lo usa per i menu.
     */
    private void swipes() {
        final float min = 7 * getResources().getDisplayMetrics().density;
        web.setOnTouchListener(new View.OnTouchListener() {
            private float x, y;
            private int last, gesture;
            @Override public boolean onTouch(View v, MotionEvent e) {
                int act = e.getActionMasked();
                if (act == MotionEvent.ACTION_DOWN) {
                    x = e.getX(); y = e.getY(); last = -1; gesture++;
                } else if (act == MotionEvent.ACTION_MOVE) {
                    for (int i = 0; i < e.getHistorySize(); i++) point(e.getHistoricalX(i), e.getHistoricalY(i));
                    point(e.getX(), e.getY());
                } else if (act == MotionEvent.ACTION_POINTER_UP && e.getActionIndex() == 0 && e.getPointerCount() > 1) {
                    x = e.getX(1); y = e.getY(1);   // resta un altro dito: si riparte da lì, senza un gesto finto
                }
                return false;
            }
            private void point(float nx, float ny) {
                float dx = nx - x, dy = ny - y, ax = Math.abs(dx), ay = Math.abs(dy), big = Math.max(ax, ay), small = Math.min(ax, ay);
                if (big < min || big <= small * 1.3f && big < min * 2.3f) return;
                int dir = ax > ay ? (dx > 0 ? 0 : 2) : (dy > 0 ? 1 : 3);
                x = nx; y = ny;
                if (dir == last) return;
                last = dir;
                web.evaluateJavascript("window.via && window.via(" + dir + "," + gesture + ")", null);
            }
        });
    }

    /** A 120 fps chiede il modo più veloce dello schermo (stessa risoluzione), altrimenti 60 Hz. Decide sempre Android: con risparmio energetico o fluidità standard resta a 60. */
    private void refreshRate(int fps) {
        Display d = getWindowManager().getDefaultDisplay();
        Display.Mode now = d.getMode(), best = null;
        float want = fps > 60 ? 120f : 60f;
        for (Display.Mode o : d.getSupportedModes()) {
            if (o.getPhysicalWidth() != now.getPhysicalWidth() || o.getPhysicalHeight() != now.getPhysicalHeight()) continue;
            if (best == null || Math.abs(o.getRefreshRate() - want) < Math.abs(best.getRefreshRate() - want)) best = o;
        }
        WindowManager.LayoutParams p = getWindow().getAttributes();
        p.preferredDisplayModeId = best == null ? 0 : best.getModeId();
        p.preferredRefreshRate = best == null ? 0 : best.getRefreshRate();
        getWindow().setAttributes(p);
        if (Build.VERSION.SDK_INT >= 35) web.setRequestedFrameRate(want);   // Android 15: altrimenti senza tocchi può scendere
    }

    private void fullscreen() {
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                c.hide(WindowInsets.Type.systemBars());
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        }
    }

    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus) fullscreen();
    }

    /** Indietro mette in pausa; se il menu è già aperto si esce. */
    @Override public void onBackPressed() {
        web.evaluateJavascript("!!(window.indietro && window.indietro())", new ValueCallback<String>() {
            @Override public void onReceiveValue(String v) {
                if (!"true".equals(v)) moveTaskToBack(true);
            }
        });
    }

    @Override protected void onPause() {
        resumed = false;
        Updates.visible = false;
        web.evaluateJavascript("window.pausa && window.pausa()", null);
        web.onPause();
        super.onPause();
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        Updates.visible = true;
        Updates.cancel(this);
        Updates.sync(this);
        web.onResume();
        Installer.onResume(this);
        check(false);
        refresh();
        if (Build.VERSION.SDK_INT >= 33 && Updates.wanted(this) && !Updates.allowed(this) && !Updates.prefs(this).getBoolean("asked", false)) ask();
    }

    @Override protected void onDestroy() {
        Installer.clearListener(installs);
        web.destroy();
        super.onDestroy();
    }
}
