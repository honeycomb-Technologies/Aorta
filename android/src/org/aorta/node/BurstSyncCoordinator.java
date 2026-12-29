package org.aorta.node;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

public final class BurstSyncCoordinator {
    public static final int BURST_JOB_ID = 19100;
    public static final long BURST_INTERVAL_MS = 30L * 60L * 1000L;
    public static final long BURST_FLEX_MS = 5L * 60L * 1000L;
    public static final long BURST_AUTO_REFRESH_MS = 2L * 60L * 1000L;
    public static final String PREF_BURST_ARMED = "burst_armed";
    public static final String PREF_BURST_NETWORK = "burst_network";
    public static final String PREF_BURST_LAST_SYNC_MS = "burst_last_sync_ms";
    private static final long STOP_WAIT_SECONDS = 8L;

    public interface BurstLogger {
        void log(String line);
    }

    public interface CancelCheck {
        boolean isCancelled();
    }

    public interface ProcessSink {
        void onProcessStarted(Process proc);
        void onProcessFinished(Process proc);
    }

    private static final Object PROCESS_LOCK = new Object();
    private static boolean foregroundActive;
    private static boolean backgroundRunning;
    private static volatile boolean backgroundCancelled;
    private static Process backgroundProcess;
    private static WeakReference<AortaNodeService> serviceRef = new WeakReference<>(null);

    private BurstSyncCoordinator() {
    }

    public static void attachService(AortaNodeService service) {
        synchronized (PROCESS_LOCK) {
            serviceRef = new WeakReference<>(service);
        }
    }

    public static void detachService(AortaNodeService service) {
        synchronized (PROCESS_LOCK) {
            if (serviceRef.get() == service) {
                serviceRef = new WeakReference<>(null);
            }
        }
    }

    public static void setForegroundActive(boolean active) {
        synchronized (PROCESS_LOCK) {
            foregroundActive = active;
        }
    }

    public static boolean tryAcquireBackgroundOwner() {
        synchronized (PROCESS_LOCK) {
            if (foregroundActive || backgroundRunning) {
                return false;
            }
            backgroundRunning = true;
            backgroundCancelled = false;
            return true;
        }
    }

    public static void setBackgroundProcess(Process proc) {
        synchronized (PROCESS_LOCK) {
            if (backgroundCancelled && proc != null) {
                proc.destroy();
                return;
            }
            backgroundProcess = proc;
        }
    }

    public static void clearBackgroundProcess(Process proc) {
        synchronized (PROCESS_LOCK) {
            if (backgroundProcess == proc) {
                backgroundProcess = null;
            }
        }
    }

    public static void releaseBackgroundOwner() {
        synchronized (PROCESS_LOCK) {
            backgroundProcess = null;
            backgroundRunning = false;
            backgroundCancelled = false;
        }
    }

    public static boolean isBackgroundCancelled() {
        return backgroundCancelled;
    }

    public static void abortBackgroundBurstIfRunning() {
        Process proc;
        synchronized (PROCESS_LOCK) {
            backgroundCancelled = true;
            proc = backgroundProcess;
            if (!backgroundRunning && proc == null) {
                return;
            }
        }
        if (proc != null) {
            terminateProcess(proc);
        }
        long deadline = System.currentTimeMillis() + 5000L;
        while (System.currentTimeMillis() < deadline) {
            synchronized (PROCESS_LOCK) {
                if (!backgroundRunning) {
                    return;
                }
            }
            try {
                Thread.sleep(100L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    public static void terminateProcess(Process proc) {
        if (proc == null) {
            return;
        }
        proc.destroy();
        try {
            if (!proc.waitFor(STOP_WAIT_SECONDS, TimeUnit.SECONDS)) {
                proc.destroyForcibly();
                proc.waitFor(3L, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            proc.destroyForcibly();
        }
    }

    public static void notifyBackgroundBurstCompleted(NodeNetwork net) {
        AortaNodeService svc;
        synchronized (PROCESS_LOCK) {
            svc = serviceRef.get();
        }
        if (svc != null) {
            svc.onBackgroundBurstCompleted(net);
        }
    }

    public static boolean isBurstArmed(Context ctx) {
        SharedPreferences prefs = ctx.getSharedPreferences(AortaNodeService.PREFS_NAME, Context.MODE_PRIVATE);
        return prefs.getBoolean(PREF_BURST_ARMED, false);
    }

    public static void setBurstArmed(Context ctx, boolean armed, NodeNetwork net) {
        SharedPreferences.Editor ed = ctx.getSharedPreferences(AortaNodeService.PREFS_NAME, Context.MODE_PRIVATE).edit();
        ed.putBoolean(PREF_BURST_ARMED, armed);
        if (net != null) {
            ed.putString(PREF_BURST_NETWORK, net.slug);
        }
        ed.apply();
    }

    public static NodeNetwork getArmedNetwork(Context ctx) {
        SharedPreferences prefs = ctx.getSharedPreferences(AortaNodeService.PREFS_NAME, Context.MODE_PRIVATE);
        String fallback = prefs.getString(AortaNodeService.PREF_NETWORK, NodeNetwork.PREVIEW.slug);
        return NodeNetwork.fromSlug(prefs.getString(PREF_BURST_NETWORK, fallback));
    }

    public static long getLastBurstSyncMs(Context ctx) {
        SharedPreferences prefs = ctx.getSharedPreferences(AortaNodeService.PREFS_NAME, Context.MODE_PRIVATE);
        return prefs.getLong(PREF_BURST_LAST_SYNC_MS, 0L);
    }

    public static void recordBurstSyncNow(Context ctx) {
        ctx.getSharedPreferences(AortaNodeService.PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putLong(PREF_BURST_LAST_SYNC_MS, System.currentTimeMillis())
                .apply();
    }

    public static void schedulePeriodicBurst(Context ctx, boolean unmeteredOnly) {
        JobScheduler scheduler = (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (scheduler == null) {
            return;
        }
        int networkType = unmeteredOnly
                ? JobInfo.NETWORK_TYPE_UNMETERED
                : JobInfo.NETWORK_TYPE_ANY;
        JobInfo job = new JobInfo.Builder(
                BURST_JOB_ID,
                new ComponentName(ctx, AortaBurstJobService.class))
                .setPeriodic(BURST_INTERVAL_MS, BURST_FLEX_MS)
                .setRequiredNetworkType(networkType)
                .setRequiresBatteryNotLow(true)
                .setRequiresStorageNotLow(true)
                .build();
        scheduler.schedule(job);
    }

    public static void cancelPeriodicBurst(Context ctx) {
        JobScheduler scheduler = (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (scheduler != null) {
            scheduler.cancel(BURST_JOB_ID);
        }
    }

    public static NodeStatusSnapshot loadSleepingBurstSnapshot(File filesDir, NodeNetwork net) {
        File statusFile = NodeStorageManager.burstStatusFile(filesDir, net);
        if (statusFile.isFile()) {
            try {
                String json = readFileText(statusFile);
                JSONObject obj = new JSONObject(json);
                long epoch = obj.optLong("epoch_num", 0L);
                long block = obj.optLong("block_num", 0L);
                long slot = obj.optLong("slot_num", 0L);
                String tipHash = obj.optString("tip_hash", "");
                long updated = statusFile.lastModified();
                String msg = block > 0L
                        ? "Synced #" + block + " · 5G radio asleep (30m burst)"
                        : "5G Burst armed · Waiting for sync";
                return new NodeStatusSnapshot(
                        NodeLifecycleState.SLEEPING_BURST,
                        net,
                        net.metricsPort,
                        block > 0L,
                        epoch,
                        block,
                        slot,
                        0,
                        tipHash,
                        msg,
                        "",
                        updated > 0L ? updated : System.currentTimeMillis());
            } catch (Exception ignored) {
            }
        }
        return new NodeStatusSnapshot(
                NodeLifecycleState.SLEEPING_BURST,
                net,
                net.metricsPort,
                false,
                0L,
                0L,
                0L,
                0,
                "",
                "5G Burst armed · Waiting for sync",
                "",
                System.currentTimeMillis());
    }

    public static boolean runMithrilFastForwardIfStale(
            Context ctx,
            NodeNetwork net,
            BurstLogger logger,
            CancelCheck cancel,
            ProcessSink procSink) {
        File filesDir = ctx.getFilesDir();
        NodeStorageManager.recoverInterruptedSwapIfAny(filesDir, net);
        if (!NodeStorageManager.needsMithrilFastForward(filesDir, net, System.currentTimeMillis())) {
            return true;
        }
        if (cancel != null && cancel.isCancelled()) {
            return false;
        }
        File binary = new File(ctx.getApplicationInfo().nativeLibraryDir, "libaorta.so");
        if (!binary.isFile() || !binary.canExecute()) {
            return false;
        }
        File rebootDir = NodeStorageManager.rebootstrapDatabaseDir(filesDir, net);
        try {
            if (rebootDir.exists()) {
                NodeStorageManager.deleteRecursive(rebootDir);
            }
        } catch (IOException e) {
            if (logger != null) {
                logger.log("Mithril fast-forward cleanup failed: " + e.getMessage());
            }
            return false;
        }
        if (logger != null) {
            logger.log("Database stale past crossover; running atomic Mithril 2-chunk fast-forward for " + net.displayName + ".");
        }
        List<String> cmd = new ArrayList<>();
        cmd.add(binary.getAbsolutePath());
        cmd.add("mithril");
        cmd.add("bootstrap");
        cmd.add("--database-path");
        cmd.add(rebootDir.getAbsolutePath());
        cmd.add("--network");
        cmd.add(net.slug);
        cmd.add("--recent-chunks");
        cmd.add("2");

        Process proc = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(NodeStorageManager.networkRoot(filesDir, net));
            pb.redirectErrorStream(true);
            proc = pb.start();
            if (procSink != null) {
                procSink.onProcessStarted(proc);
            }
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (logger != null) {
                        logger.log(line);
                    }
                }
            }
            int code = proc.waitFor();
            if (procSink != null) {
                procSink.onProcessFinished(proc);
            }
            proc = null;
            if (cancel != null && cancel.isCancelled()) {
                NodeStorageManager.deleteRecursive(rebootDir);
                return false;
            }
            if (code == 0 && NodeStorageManager.isDatabaseInitialized(rebootDir)) {
                NodeStorageManager.swapRebootstrappedDatabase(filesDir, net);
                if (logger != null) {
                    logger.log("Mithril fast-forward complete; swapped fresh ChainDB into place.");
                }
                return true;
            }
            if (logger != null) {
                logger.log("Mithril fast-forward exited with code " + code + "; keeping existing ChainDB.");
            }
            NodeStorageManager.deleteRecursive(rebootDir);
            return false;
        } catch (Exception e) {
            if (logger != null) {
                logger.log("Mithril fast-forward failed: " + e.getMessage() + "; keeping existing ChainDB.");
            }
            try {
                if (rebootDir.exists()) {
                    NodeStorageManager.deleteRecursive(rebootDir);
                }
            } catch (IOException ignored) {
            }
            return false;
        } finally {
            if (proc != null && procSink != null) {
                procSink.onProcessFinished(proc);
            }
        }
    }

    private static String readFileText(File file) throws IOException {
        StringBuilder sb = new StringBuilder((int) Math.min(file.length(), 65536L));
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            char[] buf = new char[2048];
            int n;
            while ((n = br.read(buf)) != -1) {
                sb.append(buf, 0, n);
            }
        }
        return sb.toString();
    }
}
