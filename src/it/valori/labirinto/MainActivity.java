package it.valori.labirinto;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.hardware.input.InputManager;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Looper;
import android.os.Handler;
import android.os.Bundle;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.view.Display;
import android.view.DisplayCutout;
import android.view.InputDevice;
import android.view.KeyEvent;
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
    private Cloud cloud;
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
                InputDevice d = padId < 0 ? null : InputDevice.getDevice(padId);   // si gioca col controller: vibra quello, se può
                if (d != null && d.getVibrator().hasVibrator()) v = d.getVibrator();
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
        /** Salvataggio online: vedi Cloud. */
        @JavascriptInterface public String cloud() { return cloud.state(); }
        @JavascriptInterface public void cloudLogin() { ui(new Runnable() { @Override public void run() { cloud.login(); } }); }
        @JavascriptInterface public void cloudPull() { cloud.pull(); }
        @JavascriptInterface public void cloudPush(String data, String rev) { cloud.push(data, rev); }
        @JavascriptInterface public void cloudLogout() { cloud.logout(); }
        @JavascriptInterface public void cloudErase() { cloud.erase(); }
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

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == Cloud.PICK) cloud.picked(result, data);
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        opened = i.getStringExtra(Updates.EXTRA);
        if (opened != null) web.evaluateJavascript("window.apri && window.apri()", null);
    }

    /** Controller usato per ultimo, -1 se si gioca col dito. */
    private volatile int padId = -1;
    private int padDir = -1;
    private final Handler clock = new Handler(Looper.getMainLooper());
    private final Runnable sleep = new Runnable() { @Override public void run() { web.setKeepScreenOn(false); } };
    private final InputManager.InputDeviceListener pads = new InputManager.InputDeviceListener() {
        @Override public void onInputDeviceAdded(int id) { }
        @Override public void onInputDeviceChanged(int id) { }
        @Override public void onInputDeviceRemoved(int id) {
            if (id != padId) return;
            padId = -1; padDir = -1;
            web.evaluateJavascript("window.padOff && window.padOff()", null);
        }
    };

    private static boolean isPad(InputDevice d) {
        if (d == null) return false;
        int s = d.getSources();
        return (s & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD || (s & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK;
    }

    /** Manda alla pagina un tasto o una direzione. Senza tocchi lo schermo si spegnerebbe: resta acceso per tre minuti dall'ultimo comando. */
    private void pad(int device, String code) {
        padId = device;
        web.setKeepScreenOn(true);
        clock.removeCallbacks(sleep);
        clock.postDelayed(sleep, 180000);
        web.evaluateJavascript("window.pad && window.pad(" + code + ")", null);
    }

    private void padTurn(int device, int dir) {
        if (dir == padDir) return;
        padDir = dir;
        pad(device, String.valueOf(dir));
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        boolean arrow = k >= KeyEvent.KEYCODE_DPAD_UP && k <= KeyEvent.KEYCODE_DPAD_RIGHT;
        if (!KeyEvent.isGamepadButton(k) && !(arrow && isPad(e.getDevice()))) return super.dispatchKeyEvent(e);
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        if (arrow) {
            int dir = k == KeyEvent.KEYCODE_DPAD_RIGHT ? 0 : k == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : k == KeyEvent.KEYCODE_DPAD_LEFT ? 2 : 3;
            if (down) padTurn(e.getDeviceId(), dir); else if (padDir == dir) padTurn(e.getDeviceId(), -1);
        } else if (down && e.getRepeatCount() == 0) {
            String c = k == KeyEvent.KEYCODE_BUTTON_A ? "a" : k == KeyEvent.KEYCODE_BUTTON_B ? "b" : k == KeyEvent.KEYCODE_BUTTON_Y ? "y"
                    : k == KeyEvent.KEYCODE_BUTTON_START ? "start" : k == KeyEvent.KEYCODE_BUTTON_SELECT ? "select" : null;
            if (c != null) pad(e.getDeviceId(), "'" + c + "'");
        }
        return true;   // altrimenti Android trasforma B nel tasto Indietro
    }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent e) {
        if (!e.isFromSource(InputDevice.SOURCE_JOYSTICK) || e.getActionMasked() != MotionEvent.ACTION_MOVE) return super.dispatchGenericMotionEvent(e);
        for (int i = 0; i < e.getHistorySize(); i++) stick(e, i);   // anche i colpetti più rapidi di un'immagine
        stick(e, -1);
        return true;
    }

    private static float axis(MotionEvent e, int a, int i) { return i < 0 ? e.getAxisValue(a) : e.getHistoricalAxisValue(a, i); }

    /** Croce o levetta sinistra. Serve metà corsa per cominciare; in diagonale resta la direzione di prima. */
    private void stick(MotionEvent e, int i) {
        float x = axis(e, MotionEvent.AXIS_HAT_X, i), y = axis(e, MotionEvent.AXIS_HAT_Y, i);
        if (x == 0 && y == 0) { x = axis(e, MotionEvent.AXIS_X, i); y = axis(e, MotionEvent.AXIS_Y, i); }
        float ax = Math.abs(x), ay = Math.abs(y), big = Math.max(ax, ay), small = Math.min(ax, ay);
        int dir = padDir;
        if (big < .3f) dir = -1;
        else if (big > .5f && (dir < 0 || big > small * 1.3f)) dir = ax > ay ? (x > 0 ? 0 : 2) : (y > 0 ? 1 : 3);
        padTurn(e.getDeviceId(), dir);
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
        cloud = new Cloud(this, new Cloud.Page() {
            @Override public void js(final String code) { ui(new Runnable() { @Override public void run() { if (!isDestroyed()) web.evaluateJavascript(code, null); } }); }
        });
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
        s.setMediaPlaybackRequiresUserGesture(false);   // i suoni partono anche se si usa solo il controller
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
        getSystemService(InputManager.class).registerInputDeviceListener(pads, clock);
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
                    padId = -1;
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
        padDir = -1;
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
        getSystemService(InputManager.class).unregisterInputDeviceListener(pads);
        clock.removeCallbacks(sleep);
        cloud.close();
        web.destroy();
        super.onDestroy();
    }
}
