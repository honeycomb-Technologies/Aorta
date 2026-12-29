package org.aorta.node;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.BatteryManager;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public class AortaBurstJobService extends JobService {
    private static final int LOW_BATTERY_THRESHOLD_PCT = 15;
    private static final String BACKGROUND_TIMEOUT_SECS = "120";

    @Override
    public boolean onStartJob(final JobParameters params) {
        SharedPreferences prefs = getSharedPreferences(AortaNodeService.PREFS_NAME, MODE_PRIVATE);
        PowerMode mode = PowerMode.fromSlug(prefs.getString(AortaNodeService.PREF_POWER_MODE, PowerMode.BURST.slug));
        if (!BurstSyncCoordinator.isBurstArmed(this) || !mode.isBurst) {
            BurstSyncCoordinator.cancelPeriodicBurst(this);
            return false;
        }
        boolean autoStopLow = prefs.getBoolean(AortaNodeService.PREF_AUTO_STOP_LOW_BATTERY, true);
        if (autoStopLow && isBatteryLowUnplugged()) {
            return false;
        }
        if (!BurstSyncCoordinator.tryAcquireBackgroundOwner()) {
            return false;
        }

        final NodeNetwork target = BurstSyncCoordinator.getArmedNetwork(this);
        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                boolean needsReschedule = false;
                try {
                    needsReschedule = runBackgroundBurst(target);
                } finally {
                    BurstSyncCoordinator.releaseBackgroundOwner();
                    jobFinished(params, needsReschedule);
                }
            }
        }, "aorta-bg-burst");
        worker.setDaemon(true);
        worker.start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        BurstSyncCoordinator.abortBackgroundBurstIfRunning();
        return BurstSyncCoordinator.isBurstArmed(this);
    }

    private boolean runBackgroundBurst(NodeNetwork target) {
        File filesDir = getFilesDir();
        NodeStorageManager.recoverInterruptedSwapIfAny(filesDir, target);
        try {
            NodeStorageManager.provisionBundledConfigs(this, target);
        } catch (IOException e) {
            return true;
        }
        BurstSyncCoordinator.runMithrilFastForwardIfStale(
                this,
                target,
                null,
                new BurstSyncCoordinator.CancelCheck() {
                    @Override
                    public boolean isCancelled() {
                        return BurstSyncCoordinator.isBackgroundCancelled();
                    }
                },
                new BurstSyncCoordinator.ProcessSink() {
                    @Override
                    public void onProcessStarted(Process proc) {
                        BurstSyncCoordinator.setBackgroundProcess(proc);
                    }

                    @Override
                    public void onProcessFinished(Process proc) {
                        BurstSyncCoordinator.clearBackgroundProcess(proc);
                    }
                });
        if (BurstSyncCoordinator.isBackgroundCancelled()) {
            return false;
        }

        File cfgDir = NodeStorageManager.configDir(filesDir, target);
        File dbDir = NodeStorageManager.databaseDir(filesDir, target);
        File burstDir = NodeStorageManager.burstDir(filesDir, target);
        File sockFile = NodeStorageManager.socketFile(filesDir, target);
        boolean initialized = NodeStorageManager.isDatabaseInitialized(dbDir);
        if (!initialized) {
            long avail = NodeStorageManager.availableBytes(filesDir);
            if (avail > 0L && avail < target.minFreeBytes) {
                return false;
            }
        }
        if (sockFile.exists()) {
            sockFile.delete();
        }
        File binary = new File(getApplicationInfo().nativeLibraryDir, "libaorta.so");
        if (!binary.isFile() || !binary.canExecute()) {
            return false;
        }

        List<String> cmd = new ArrayList<>();
        cmd.add(binary.getAbsolutePath());
        cmd.add("run");
        cmd.add("--config");
        cmd.add(new File(cfgDir, "config.json").getAbsolutePath());
        cmd.add("--topology");
        cmd.add(new File(cfgDir, "topology.json").getAbsolutePath());
        cmd.add("--database-path");
        cmd.add(dbDir.getAbsolutePath());
        cmd.add("--socket-path");
        cmd.add(sockFile.getAbsolutePath());
        cmd.add("--host-addr");
        cmd.add("127.0.0.1");
        cmd.add("--port");
        cmd.add("0");
        cmd.add("--power-profile");
        cmd.add("eco");
        cmd.add("--burst-sync");
        cmd.add("--burst-snapshot-dir");
        cmd.add(burstDir.getAbsolutePath());
        cmd.add("--burst-timeout-secs");
        cmd.add(BACKGROUND_TIMEOUT_SECS);
        cmd.add("--log-level");
        cmd.add("warn");
        cmd.add("--log-format");
        cmd.add("json");
        if (!initialized) {
            cmd.add("--mithril-bootstrap");
            cmd.add("--mithril-network");
            cmd.add(target.slug);
            cmd.add("--mithril-recent-chunks");
            cmd.add("2");
        }

        Process proc = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(NodeStorageManager.networkRoot(filesDir, target));
            pb.redirectErrorStream(true);
            proc = pb.start();
            BurstSyncCoordinator.setBackgroundProcess(proc);
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                while (br.readLine() != null) {
                }
            }
            int code = proc.waitFor();
            if (code == 0) {
                BurstSyncCoordinator.recordBurstSyncNow(this);
                BurstSyncCoordinator.notifyBackgroundBurstCompleted(target);
                return false;
            }
            return BurstSyncCoordinator.isBurstArmed(this);
        } catch (Exception e) {
            return BurstSyncCoordinator.isBurstArmed(this);
        } finally {
            if (proc != null) {
                BurstSyncCoordinator.clearBackgroundProcess(proc);
            }
        }
    }

    private boolean isBatteryLowUnplugged() {
        Intent bat = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (bat == null) {
            return false;
        }
        int status = bat.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
        if (status == BatteryManager.BATTERY_STATUS_CHARGING
                || status == BatteryManager.BATTERY_STATUS_FULL) {
            return false;
        }
        int level = bat.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = bat.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
        if (level < 0 || scale <= 0) {
            return false;
        }
        return ((level * 100) / scale) < LOW_BATTERY_THRESHOLD_PCT;
    }
}
