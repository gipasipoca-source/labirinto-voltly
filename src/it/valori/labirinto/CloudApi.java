package it.valori.labirinto;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * Le richieste a Firebase, senza librerie di Google: accesso (Identity Toolkit) e un solo documento per giocatore (Firestore).
 * La chiave API non è un segreto: dice solo quale progetto usare. A proteggere i dati sono le regole di Firestore.
 */
final class CloudApi {
    static final class Failure extends IOException {
        final int code;
        final String why;
        Failure(int code, String why) { super(code + " " + why); this.code = code; this.why = why; }
    }

    static final class Saved {
        final String data, rev;   // data null = online non c'è ancora niente
        Saved(String data, String rev) { this.data = data; this.rev = rev; }
    }

    static final class Session {
        String uid, email, refresh, token;
        long until;
    }

    private static final int TIMEOUT_MS = 12000, MAX_BYTES = 1 << 20;
    private final String key, project, pack, cert;
    String auth = "https://identitytoolkit.googleapis.com/v1/", tokens = "https://securetoken.googleapis.com/v1/", store = "https://firestore.googleapis.com/v1/";

    CloudApi(String key, String project, String pack, String cert) { this.key = key; this.project = project; this.pack = pack; this.cert = cert; }

    /** Scambia il permesso dell'account Google con un accesso a Firebase. */
    Session signIn(String google) throws IOException, JSONException {
        JSONObject q = new JSONObject().put("postBody", "access_token=" + enc(google) + "&providerId=google.com").put("requestUri", "http://localhost")
                .put("returnSecureToken", true).put("returnIdpCredential", false);
        JSONObject o = call("POST", auth + "accounts:signInWithIdp?key=" + enc(key), null, q.toString(), "application/json");
        Session s = new Session();
        s.uid = o.getString("localId");
        s.email = o.optString("email", "");
        s.refresh = o.getString("refreshToken");
        s.token = o.getString("idToken");
        s.until = System.currentTimeMillis() + (o.optLong("expiresIn", 3600) - 120) * 1000;
        return s;
    }

    /** L'accesso dura un'ora, poi si rinnova da solo. */
    void fresh(Session s) throws IOException, JSONException {
        if (s.token != null && System.currentTimeMillis() < s.until) return;
        JSONObject o = call("POST", tokens + "token?key=" + enc(key), null, "grant_type=refresh_token&refresh_token=" + enc(s.refresh), "application/x-www-form-urlencoded");
        s.token = o.getString("id_token");
        s.refresh = o.optString("refresh_token", s.refresh);
        s.until = System.currentTimeMillis() + (o.optLong("expires_in", 3600) - 120) * 1000;
    }

    private String doc(Session s) throws IOException { return store + "projects/" + enc(project) + "/databases/(default)/documents/salvataggi/" + enc(s.uid); }

    Saved read(Session s) throws IOException, JSONException {
        fresh(s);
        try {
            JSONObject o = call("GET", doc(s), s.token, null, null);
            JSONObject f = o.optJSONObject("fields"), m = f == null ? null : f.optJSONObject("mem");
            return new Saved(m == null ? null : m.optString("stringValue", null), o.getString("updateTime"));
        } catch (Failure e) {
            if (e.code == 404 && "NOT_FOUND".equals(e.why)) return new Saved(null, "");
            throw e;
        }
    }

    /** Scrive solo se online c'è ancora la versione vista per ultima (rev; vuota = nessuna): un altro telefono non viene mai coperto. */
    String write(Session s, String data, String rev) throws IOException, JSONException {
        fresh(s);
        String when = rev == null || rev.isEmpty() ? "currentDocument.exists=false" : "currentDocument.updateTime=" + enc(rev);
        JSONObject q = new JSONObject().put("fields", new JSONObject().put("mem", new JSONObject().put("stringValue", data)));
        try {
            return call("PATCH", doc(s) + "?" + when, s.token, q.toString(), "application/json").getString("updateTime");
        } catch (Failure e) {
            if (e.code == 409 || e.code == 412 || "FAILED_PRECONDITION".equals(e.why) || "ALREADY_EXISTS".equals(e.why) || e.code == 404 && !rev.isEmpty()) throw new Failure(409, "conflict");
            throw e;
        }
    }

    /** Toglie da Firebase il salvataggio e l'utente. */
    void erase(Session s) throws IOException, JSONException {
        fresh(s);
        call("DELETE", doc(s), s.token, null, null);
        call("POST", auth + "accounts:delete?key=" + enc(key), null, new JSONObject().put("idToken", s.token).toString(), "application/json");
    }

    private static String enc(String s) throws IOException { return URLEncoder.encode(s, "UTF-8"); }

    private JSONObject call(String method, String address, String token, String body, String type) throws IOException, JSONException {
        HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
        try {
            c.setConnectTimeout(TIMEOUT_MS);
            c.setReadTimeout(TIMEOUT_MS);
            c.setUseCaches(false);
            c.setInstanceFollowRedirects(false);
            // HttpURLConnection di Java non conosce PATCH (quello di Android sì): così funziona ovunque
            if (method.equals("PATCH")) { c.setRequestMethod("POST"); c.setRequestProperty("X-HTTP-Method-Override", "PATCH"); } else c.setRequestMethod(method);
            c.setRequestProperty("User-Agent", "Sparkle-Maze");
            c.setRequestProperty("X-Android-Package", pack);   // per una chiave limitata a questa app
            c.setRequestProperty("X-Android-Cert", cert);
            if (token != null) c.setRequestProperty("Authorization", "Bearer " + token);
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", type);
                c.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
            }
            int code = c.getResponseCode();
            String text = text(code >= 400 ? c.getErrorStream() : c.getInputStream());
            if (code == 200) return new JSONObject(text.isEmpty() ? "{}" : text);
            throw new Failure(code, reason(text));
        } finally {
            c.disconnect();
        }
    }

    /** Identity Toolkit scrive il motivo in message ("CODICE : spiegazione"), Firestore in status. */
    static String reason(String text) {
        try {
            JSONObject e = new JSONObject(text).getJSONObject("error");
            String st = e.optString("status", ""), m = e.optString("message", "").split("[ :]")[0];
            return m.matches("[A-Z0-9_]{6,60}") ? m : st;
        } catch (JSONException | RuntimeException x) {
            return "";
        }
    }

    private static String text(InputStream in) throws IOException {
        if (in == null) return "";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        for (int n; (n = in.read(buf)) > 0; ) {
            out.write(buf, 0, n);
            if (out.size() > MAX_BYTES) throw new IOException("risposta troppo grande");
        }
        return out.toString("UTF-8");
    }
}
