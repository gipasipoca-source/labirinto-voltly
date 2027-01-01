package it.valori.labirinto;

import android.accounts.Account;
import android.accounts.AccountManager;
import android.accounts.AccountManagerCallback;
import android.accounts.AccountManagerFuture;
import android.accounts.AuthenticatorException;
import android.accounts.OperationCanceledException;
import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Salvataggio online facoltativo. Parte solo se si entra con Google dalle Opzioni; senza rete il gioco va avanti e riprova dopo.
 * Che cosa tenere quando due telefoni hanno dati diversi lo decide la pagina: qui si legge e si scrive soltanto.
 */
final class Cloud {
    interface Page { void js(String code); }

    static final int PICK = 7;
    private static final String SCOPE = "oauth2:openid https://www.googleapis.com/auth/userinfo.email https://www.googleapis.com/auth/userinfo.profile";
    private static final String CERT = "B5B8CE81CC88679F2E7A47B488D86178ABCB89B3";

    private final Activity act;
    private final Page page;
    private final CloudApi api;
    private final File file;   // fuori dal backup di Android: l'accesso resta su questo telefono
    private final boolean ready;
    private final ExecutorService line = Executors.newSingleThreadExecutor();   // una richiesta alla volta, in ordine
    private volatile CloudApi.Session me;

    Cloud(Activity act, Page page) {
        this.act = act;
        this.page = page;
        String key = act.getString(R.string.firebase_key), project = act.getString(R.string.firebase_project);
        ready = !key.isEmpty() && !project.isEmpty();
        api = new CloudApi(key, project, act.getPackageName(), CERT);
        file = new File(act.getNoBackupFilesDir(), "cloud.json");
        me = load();
    }

    String state() {
        CloudApi.Session s = me;
        try {
            return new JSONObject().put("ready", ready).put("in", s != null).put("email", s == null ? "" : s.email).toString();
        } catch (JSONException e) {
            return "{}";
        }
    }

    void login() {
        if (!ready) return;
        try {
            act.startActivityForResult(AccountManager.newChooseAccountIntent(null, null, new String[]{"com.google"}, null, null, null, null), PICK);
        } catch (RuntimeException e) {
            fail("account");
        }
    }

    void picked(int result, Intent data) {
        String name = data == null ? null : data.getStringExtra(AccountManager.KEY_ACCOUNT_NAME), type = data == null ? null : data.getStringExtra(AccountManager.KEY_ACCOUNT_TYPE);
        if (result != Activity.RESULT_OK || name == null || !"com.google".equals(type)) { fail("cancel"); return; }
        token(new Account(name, type), true);
    }

    /** Android chiede il consenso, se serve, e dà un permesso valido solo per sapere chi sei (nome ed email). */
    private void token(final Account who, final boolean again) {
        final AccountManager m = AccountManager.get(act);
        try {
            m.getAuthToken(who, SCOPE, null, act, new AccountManagerCallback<Bundle>() {
                @Override public void run(AccountManagerFuture<Bundle> f) {
                    try {
                        final String t = f.getResult().getString(AccountManager.KEY_AUTHTOKEN);
                        if (t == null) { fail("token"); return; }
                        signIn(who, t, again);
                    } catch (OperationCanceledException e) {
                        fail("cancel");
                    } catch (AuthenticatorException e) {
                        fail("google");
                    } catch (IOException e) {
                        fail("network");
                    } catch (RuntimeException e) {
                        fail("google");
                    }
                }
            }, null);
        } catch (RuntimeException e) {
            fail("google");
        }
    }

    private void signIn(final Account who, final String t, final boolean again) {
        line.execute(new Runnable() { @Override public void run() {
            try {
                CloudApi.Session s = api.signIn(t);
                me = s;
                store(s);
                page.js("window.cloudIn && window.cloudIn()");
            } catch (CloudApi.Failure e) {
                if (again && e.code == 400) {   // permesso vecchio rimasto in memoria: se ne chiede uno nuovo, una volta sola
                    AccountManager.get(act).invalidateAuthToken("com.google", t);
                    act.runOnUiThread(new Runnable() { @Override public void run() { token(who, false); } });
                } else fail(e);
            } catch (Exception e) {
                fail(e);
            }
        } });
    }

    void pull() {
        final CloudApi.Session s = me;
        if (s == null) return;
        line.execute(new Runnable() { @Override public void run() {
            try {
                CloudApi.Saved d = api.read(s);
                keep(s);
                if (me == s) page.js("window.cloudGot && window.cloudGot(" + (d.data == null ? "null" : JSONObject.quote(d.data)) + "," + JSONObject.quote(d.rev) + ")");
            } catch (Exception e) {
                fail(e);
            }
        } });
    }

    void push(final String data, final String rev) {
        final CloudApi.Session s = me;
        if (s == null || data == null || data.length() > 100000) return;
        line.execute(new Runnable() { @Override public void run() {
            try {
                String now = api.write(s, data, rev == null ? "" : rev);
                keep(s);
                if (me == s) page.js("window.cloudSent && window.cloudSent(" + JSONObject.quote(now) + ")");
            } catch (Exception e) {
                fail(e);
            }
        } });
    }

    void logout() { me = null; file.delete(); }

    void erase() {
        final CloudApi.Session s = me;
        if (s == null) return;
        line.execute(new Runnable() { @Override public void run() {
            try {
                api.erase(s);
                logout();
                page.js("window.cloudErased && window.cloudErased()");
            } catch (Exception e) {
                fail(e);
            }
        } });
    }

    void close() { line.shutdown(); }

    private void fail(Exception e) {
        if (!(e instanceof CloudApi.Failure)) { fail(e instanceof IOException ? "network" : "answer"); return; }
        CloudApi.Failure f = (CloudApi.Failure) e;
        // accesso revocato o utente cancellato: si torna a "non collegato"
        if (f.why.equals("TOKEN_EXPIRED") || f.why.equals("USER_DISABLED") || f.why.equals("USER_NOT_FOUND") || f.why.equals("INVALID_REFRESH_TOKEN")) { logout(); fail("out"); return; }
        fail(f.why.equals("conflict") ? "conflict" : f.code >= 500 || f.code == 429 ? "busy" : f.code + " " + f.why);
    }

    private void fail(String why) { page.js("window.cloudErr && window.cloudErr(" + JSONObject.quote(why) + ")"); }

    private String kept = "";

    /** Il rinnovo può cambiare la chiave di accesso: si riscrive solo in quel caso. */
    private void keep(CloudApi.Session s) { if (me == s && !s.refresh.equals(kept)) store(s); }

    private void store(CloudApi.Session s) {
        try (FileOutputStream o = new FileOutputStream(file)) {
            o.write(new JSONObject().put("uid", s.uid).put("email", s.email).put("refresh", s.refresh).toString().getBytes("UTF-8"));
            kept = s.refresh;
        } catch (IOException | JSONException e) {
            // si dovrà rientrare alla prossima apertura
        }
    }

    private CloudApi.Session load() {
        if (!ready || !file.exists()) return null;
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] b = new byte[(int) Math.min(file.length(), 20000)];
            int n = 0;
            for (int k; n < b.length && (k = in.read(b, n, b.length - n)) > 0; ) n += k;
            JSONObject o = new JSONObject(new String(b, 0, n, "UTF-8"));
            CloudApi.Session s = new CloudApi.Session();
            s.uid = o.getString("uid"); s.email = o.optString("email", ""); s.refresh = kept = o.getString("refresh");
            return s;
        } catch (IOException | JSONException e) {
            return null;
        }
    }
}
