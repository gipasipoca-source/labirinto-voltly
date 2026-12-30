package it.valori.labirinto;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Resources;
import android.os.Build;

import org.json.JSONObject;

/** Aggiornamenti sul telefono: le regole sono in UpdateFlow, qui ci sono le preferenze, il controllo in sottofondo e la notifica di Android. */
final class Updates {
    static final String EXTRA = "apri";
    private static final String CHANNEL = "updates";
    private static final int JOB = 1, NOTE = 1;
    private static final long EVERY = 6 * UpdateFlow.HOUR;
    /** Il gioco è sullo schermo: lì c'è già l'avviso nel menu, la notifica non serve. */
    static volatile boolean visible;
    private static UpdateFlow flow;

    private Updates() { }

    static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences("updates", Context.MODE_PRIVATE);
    }

    static synchronized UpdateFlow flow(Context c) {
        if (flow == null) flow = new UpdateFlow(new Prefs(prefs(c)), BuildConfig.VERSION_NAME);
        return flow;
    }

    /** Notifiche volute (scelta nelle opzioni) e permesse da Android. */
    static boolean wanted(Context c) { return prefs(c).getBoolean("notify", true); }

    static boolean allowed(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false;
        NotificationChannel ch = nm.getNotificationChannel(CHANNEL);
        return nm.areNotificationsEnabled() && (ch == null || ch.getImportance() != NotificationManager.IMPORTANCE_NONE);
    }

    /** Programma il controllo ogni 6 ore circa, con la rete, o lo toglie se il controllo automatico o le notifiche sono spenti. */
    static void sync(Context c) {
        try {
            JobScheduler js = c.getSystemService(JobScheduler.class);
            if (!wanted(c) || !prefs(c).getBoolean("auto", true)) {
                js.cancel(JOB);
                cancel(c);
            } else if (js.getPendingJob(JOB) == null) {
                js.schedule(new JobInfo.Builder(JOB, new ComponentName(c, UpdateJob.class)).setPeriodic(EVERY)
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build());
            }
        } catch (RuntimeException e) {
            // resta il controllo all'apertura del gioco
        }
    }

    static void cancel(Context c) { c.getSystemService(NotificationManager.class).cancel(NOTE); }

    /** Una sola notifica per versione, mai se è stata rimandata con "Più tardi" da meno di 24 ore. */
    static void maybeNotify(Context c) {
        UpdateFlow f = flow(c);
        if (visible || !wanted(c) || !allowed(c) || !f.notifyDue(System.currentTimeMillis())) return;
        String v = f.latest();
        boolean it = italian(c);
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, it ? "Aggiornamenti" : "Updates", NotificationManager.IMPORTANCE_DEFAULT));
        Intent open = new Intent(c, MainActivity.class).putExtra(EXTRA, "upd").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        nm.notify(NOTE, new Notification.Builder(c, CHANNEL).setSmallIcon(R.drawable.ic_notifica).setColor(0xffffd23f)
                .setContentTitle(it ? "Labirinto Voltly " + v + " è disponibile" : "Labirinto Voltly " + v + " is available")
                .setContentText(it ? "Tocca per aggiornare il gioco." : "Tap to update the game.")
                .setContentIntent(PendingIntent.getActivity(c, 1, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT))
                .setAutoCancel(true).build());
        f.notified(v);
    }

    /** La lingua scelta nel gioco; se è automatica, quella del telefono. */
    private static boolean italian(Context c) {
        try {
            String l = new JSONObject(c.getSharedPreferences("gioco", Context.MODE_PRIVATE).getString("mem", "{}")).optString("lang", "auto");
            if ("it".equals(l) || "en".equals(l)) return "it".equals(l);
        } catch (Exception e) {
            // si usa la lingua del telefono
        }
        return "it".equals(Resources.getSystem().getConfiguration().getLocales().get(0).getLanguage());
    }

    private static final class Prefs implements UpdateFlow.KV {
        private final SharedPreferences p;
        Prefs(SharedPreferences p) { this.p = p; }
        @Override public long getLong(String k, long d) { return p.getLong(k, d); }
        @Override public String getString(String k, String d) { return p.getString(k, d); }
        @Override public boolean getBoolean(String k, boolean d) { return p.getBoolean(k, d); }
        @Override public void putLong(String k, long v) { p.edit().putLong(k, v).apply(); }
        @Override public void putString(String k, String v) { p.edit().putString(k, v).apply(); }
        @Override public void putBoolean(String k, boolean v) { p.edit().putBoolean(k, v).apply(); }
    }
}
