package cn.wordedge.app;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.util.Log;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class RecordingPackJob extends JobService {
    private final ExecutorService workers = Executors.newFixedThreadPool(2);
    private final Map<JobParameters, AtomicBoolean> running = new HashMap<>();

    @Override
    public boolean onStartJob(JobParameters params) {
        String id = params.getExtras().getString("pack");
        AtomicBoolean stopped = new AtomicBoolean();
        running.put(params, stopped);
        workers.execute(() -> {
            boolean retry = true;
            try {
                retry = RecordingPacks.run(RecordingStore.get(this), RecordingPacks.Choice.parse(id), stopped::get);
            } catch (Exception error) {
                Log.w("RecordingPackJob", "Recording package interrupted", error);
            }
            boolean remaining = retry;
            getMainExecutor().execute(() -> {
                if (running.remove(params) != null && !stopped.get()) jobFinished(params, remaining);
            });
        });
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        AtomicBoolean stopped = running.remove(params);
        if (stopped != null) stopped.set(true);
        return true;
    }

    @Override
    public void onDestroy() {
        for (AtomicBoolean stopped : running.values()) stopped.set(true);
        running.clear();
        workers.shutdownNow();
        super.onDestroy();
    }
}
