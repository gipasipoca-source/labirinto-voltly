package it.valori.labirinto;

/**
 * Regole degli aggiornamenti, in Java puro, prese da Voltly: controllo automatico all'apertura, al massimo uno ogni ora (dopo un errore
 * si riprova dopo 15 minuti); l'avviso rimandato con "Più tardi" non ricompare per 24 ore, a meno che esca una versione ancora più recente.
 */
final class UpdateFlow {
    interface KV {
        long getLong(String key, long def);
        String getString(String key, String def);
        boolean getBoolean(String key, boolean def);
        void putLong(String key, long value);
        void putString(String key, String value);
        void putBoolean(String key, boolean value);
    }

    static final long HOUR = 60L * 60 * 1000, RETRY = 15L * 60 * 1000, POSTPONE = 24L * HOUR;
    private final KV kv;
    private final String installed;
    private boolean checking, error;
    private String why = "";

    UpdateFlow(KV kv, String installed) {
        this.kv = kv;
        this.installed = installed;
    }

    static boolean autoDue(long now, long last, boolean failed) {
        return last <= 0 || now < last || now - last >= (failed ? RETRY : HOUR);
    }

    static boolean noticeDue(String latest, String postVer, long postAt, long now) {
        return postVer.isEmpty() || UpdateRules.isNewer(latest, postVer) || now < postAt || now - postAt >= POSTPONE;
    }

    synchronized boolean begin(boolean manual, long now) {
        if (checking) return false;
        if (!manual && (!kv.getBoolean("auto", true) || !autoDue(now, kv.getLong("attempt", 0), kv.getBoolean("failed", false)))) return false;
        kv.putLong("attempt", now);
        checking = true;
        if (manual) error = false;
        return true;
    }

    /** r nullo = controllo fallito: quello automatico non mostra niente, quello manuale mostra l'errore. */
    synchronized void finish(ReleaseInfo r, boolean manual, long now, String reason) {
        checking = false;
        kv.putBoolean("failed", r == null);
        if (r == null) {
            if (manual) { error = true; why = reason == null ? "" : reason; }
            return;
        }
        error = false;
        kv.putLong("checked", now);
        kv.putString("latest", r.version);
        kv.putString("target", r.target);
        kv.putString("page", r.page);
        kv.putString("notes", r.notes);
        kv.putLong("size", r.size);
        if (manual && UpdateRules.isNewer(r.version, installed)) later(r.version, now);   // l'ha già visto
    }

    synchronized void later(String version, long now) {
        kv.putString("postVer", version);
        kv.putLong("postAt", now);
    }

    /** Notifica dovuta: versione nuova, mai notificata prima e non rimandata nelle ultime 24 ore. */
    synchronized boolean notifyDue(long now) {
        String done = kv.getString("notifiedVer", "");
        return available() && (done.isEmpty() || UpdateRules.isNewer(latest(), done))
                && noticeDue(latest(), kv.getString("postVer", ""), kv.getLong("postAt", 0), now);
    }

    void notified(String version) { kv.putString("notifiedVer", version); }

    void setAuto(boolean on) { kv.putBoolean("auto", on); }

    String latest() { return kv.getString("latest", ""); }

    long size() { return kv.getLong("size", 0); }

    boolean available() { return UpdateRules.isNewer(latest(), installed); }

    String apk() {
        String t = kv.getString("target", "");
        return UpdateRules.isApkDownload(t) ? t : "";
    }

    String page() {
        String p = kv.getString("page", "");
        return UpdateRules.isReleasePage(p) ? p : UpdateRules.RELEASES_PAGE;
    }

    synchronized String json(long now, String lang, String download, String notify) {
        boolean av = available();
        String status = error ? "error" : kv.getLong("checked", 0) == 0 ? "none" : av ? "available" : "uptodate";
        return "{\"version\":" + q(installed) + ",\"auto\":" + kv.getBoolean("auto", true) + ",\"checking\":" + checking
                + ",\"status\":" + q(status) + ",\"why\":" + q(error ? why : "") + ",\"available\":" + av + ",\"latest\":" + q(latest())
                + ",\"apk\":" + !apk().isEmpty() + ",\"notes\":" + q(av ? ReleaseNotes.forLanguage(kv.getString("notes", ""), lang) : "")
                + ",\"notice\":" + (av && noticeDue(latest(), kv.getString("postVer", ""), kv.getLong("postAt", 0), now))
                + ",\"notify\":" + q(notify) + ",\"dl\":" + download + "}";
    }

    static String q(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c < 0x20 || c == 0x7f || c == '\u2028' || c == '\u2029' || c == '<' || c == '>') b.append(String.format("\\u%04x", (int) c));
            else b.append(c);
        }
        return b.append('"').toString();
    }
}
