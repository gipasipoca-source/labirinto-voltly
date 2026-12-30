package it.valori.labirinto;

import android.app.job.JobParameters;
import android.app.job.JobService;

/** Controllo in sottofondo: la stessa richiesta a GitHub che il gioco fa quando si apre, poi eventualmente la notifica. */
public class UpdateJob extends JobService {
    @Override public boolean onStartJob(final JobParameters params) {
        new Thread("update-job") {
            @Override public void run() {
                try {
                    UpdateFlow f = Updates.flow(UpdateJob.this);
                    if (f.begin(false, System.currentTimeMillis())) {
                        ReleaseInfo r = null;
                        try {
                            r = UpdateChecker.fetch();
                        } catch (Exception e) {
                            // niente rete o GitHub non risponde: si riprova la prossima volta
                        }
                        f.finish(r, false, System.currentTimeMillis(), null);
                    }
                    Updates.maybeNotify(UpdateJob.this);
                } finally {
                    jobFinished(params, false);
                }
            }
        }.start();
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) { return false; }
}
