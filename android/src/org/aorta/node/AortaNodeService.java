package org.aorta.node;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

public class AortaNodeService extends Service {
    public static final String ACTION_START = "org.aorta.node.action.START";
    public static final String ACTION_STOP = "org.aorta.node.action.STOP";
    public static final String ACTION_SYNC_NOW = "org.aorta.node.action.SYNC_NOW";
    public static final String EXTRA_NETWORK = "org.aorta.node.extra.NETWORK";
    public static final String EXTRA_VALIDATE_DB = "org.aorta.node.extra.VALIDATE_DB";
    public static final String EXTRA_INBOUND_P2P = "org.aorta.node.extra.INBOUND_P2P";
    public static final String EXTRA_POWER_MODE = "org.aorta.node.extra.POWER_MODE";
    public static final String EXTRA_UNMETERED_ONLY = "org.aorta.node.extra.UNMETERED_ONLY";
    public static final String EXTRA_AUTO_STOP_LOW_BATTERY = "org.aorta.node.extra.AUTO_STOP_LOW_BATTERY";

    public static final String PREFS_NAME = "aorta_node_prefs";
    public static final String PREF_NETWORK = "selected_network";
    public static final String PREF_VALIDATE_NEXT = "validate_next";
    public static final String PREF_INBOUND_P2P = "inbound_p2p";
    public static final String PREF_POWER_MODE = "power_mode";
    public static final String PREF_UNMETERED_ONLY = "unmetered_only";
    public static final String PREF_AUTO_STOP_LOW_BATTERY = "auto_stop_low_battery";

    private static final String CHANNEL_ID = "aorta_node";
    private static final int NOTIFICATION_ID = 1001;
    private static final int LOG_RING_CAPACITY = 400;
    private static final long STOP_WAIT_SECONDS = 8L;
    private static final long CPU_WAKE_TIMEOUT_MS = 30L * 60L * 1000L;
    private static final long SCREEN_OFF_SYNCED_POLL_MS = 60000L;
    private static final long SCREEN_OFF_SYNCING_POLL_MS = 15000L;
    private static final long NOTIFICATION_THROTTLE_MS = 15000L;
    private static final int LOW_BATTERY_THRESHOLD_PCT = 15;

    public interface StatusListener {
        void onStatusChanged(NodeStatusSnapshot snapshot);
        void onLogAppended();
    }

    public final class LocalBinder extends Binder {
        public AortaNodeService getService() {
            return AortaNodeService.this;
        }
    }

    private final IBinder binder = new LocalBinder();
    private final ExecutorService coordinator = Executors.newSingleThreadExecutor();
    private final Object stateLock = new Object();
    private final Object lockMonitor = new Object();
    private final Object pollMonitor = new Object();
    private final ArrayDeque<String> logRing = new ArrayDeque<>(LOG_RING_CAPACITY);
    private final List<StatusListener> listeners = new ArrayList<>();
    private final AtomicLong generation = new AtomicLong(0L);

    private volatile NodeStatusSnapshot snapshot = NodeStatusSnapshot.idle(NodeNetwork.PREVIEW);
    private volatile Process activeProcess;
    private volatile boolean foregroundActive;
    private volatile PowerMode requestedPowerMode = PowerMode.BURST;
    private volatile PowerMode effectivePowerMode = PowerMode.BURST;
    private volatile boolean unmeteredOnly;
    private volatile boolean autoStopLowBattery = true;
    private volatile boolean pausedForMeteredNetwork;
    private volatile boolean screenInteractive = true;
    private volatile NodeNetwork activeTarget = NodeNetwork.PREVIEW;
    private volatile boolean activeInboundP2p;
    private volatile boolean receiversRegistered;
    private volatile boolean networkCallbackRegistered;
    private volatile String lastNotificationText = "";
    private volatile long lastNotificationUnixMs;

    private PowerManager.WakeLock cpuWakeLock;
    private WifiManager.WifiLock wifiLock;

    private final BroadcastReceiver powerReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) {
                return;
            }
            String action = intent.getAction();
            if (Intent.ACTION_SCREEN_ON.equals(action)) {
                screenInteractive = true;
                wakePoller();
                return;
            }
            if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                screenInteractive = false;
                return;
            }
            if (PowerManager.ACTION_POWER_SAVE_MODE_CHANGED.equals(action)) {
                effectivePowerMode = resolveEffectivePowerMode(requestedPowerMode);
                syncPowerLocks(effectivePowerMode, snapshot.synced);
                wakePoller();
                return;
            }
            if (Intent.ACTION_BATTERY_CHANGED.equals(action)) {
                handleBatteryChanged(intent);
            }
        }
    };

    private final ConnectivityManager.NetworkCallback networkCallback = new ConnectivityManager.NetworkCallback() {
        @Override
        public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
            boolean isUnmetered = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
            handleNetworkChanged(isUnmetered);
        }

        @Override
        public void onLost(Network network) {
            handleNetworkChanged(isActiveNetworkUnmetered());
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        ensureNotificationChannel();
        BurstSyncCoordinator.attachService(this);
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        NodeNetwork saved = NodeNetwork.fromSlug(prefs.getString(PREF_NETWORK, NodeNetwork.PREVIEW.slug));
        activeTarget = saved;
        requestedPowerMode = PowerMode.fromSlug(prefs.getString(PREF_POWER_MODE, PowerMode.BURST.slug));
        effectivePowerMode = resolveEffectivePowerMode(requestedPowerMode);
        unmeteredOnly = prefs.getBoolean(PREF_UNMETERED_ONLY, false);
        autoStopLowBattery = prefs.getBoolean(PREF_AUTO_STOP_LOW_BATTERY, true);
        screenInteractive = queryScreenInteractive();
        if (BurstSyncCoordinator.isBurstArmed(this) && requestedPowerMode.isBurst) {
            NodeNetwork armedNet = BurstSyncCoordinator.getArmedNetwork(this);
            activeTarget = armedNet;
            snapshot = BurstSyncCoordinator.loadSleepingBurstSnapshot(getFilesDir(), armedNet);
            BurstSyncCoordinator.schedulePeriodicBurst(this, unmeteredOnly);
        } else {
            snapshot = NodeStatusSnapshot.idle(saved);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            return START_NOT_STICKY;
        }
        String action = intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopNode();
            return START_NOT_STICKY;
        }
        if (ACTION_SYNC_NOW.equals(action)) {
            if (activeProcess == null) {
                SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
                boolean validateDb = prefs.getBoolean(PREF_VALIDATE_NEXT, false);
                boolean inboundP2p = prefs.getBoolean(PREF_INBOUND_P2P, false);
                boolean wifiOnly = prefs.getBoolean(PREF_UNMETERED_ONLY, false);
                boolean lowBatStop = prefs.getBoolean(PREF_AUTO_STOP_LOW_BATTERY, true);
                startOrSwitch(activeTarget, validateDb, inboundP2p, PowerMode.BURST, wifiOnly, lowBatStop);
            }
            return START_NOT_STICKY;
        }
        if (ACTION_START.equals(action)) {
            SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
            String slug = intent.getStringExtra(EXTRA_NETWORK);
            if (slug == null || slug.isEmpty()) {
                slug = prefs.getString(PREF_NETWORK, NodeNetwork.PREVIEW.slug);
            }
            NodeNetwork net = NodeNetwork.fromSlug(slug);
            boolean validateDb = intent.getBooleanExtra(EXTRA_VALIDATE_DB, prefs.getBoolean(PREF_VALIDATE_NEXT, false));
            boolean inboundP2p = intent.getBooleanExtra(EXTRA_INBOUND_P2P, prefs.getBoolean(PREF_INBOUND_P2P, false));
            String modeSlug = intent.getStringExtra(EXTRA_POWER_MODE);
            if (modeSlug == null || modeSlug.isEmpty()) {
                modeSlug = prefs.getString(PREF_POWER_MODE, PowerMode.BURST.slug);
            }
            PowerMode mode = PowerMode.fromSlug(modeSlug);
            boolean wifiOnly = intent.getBooleanExtra(EXTRA_UNMETERED_ONLY, prefs.getBoolean(PREF_UNMETERED_ONLY, false));
            boolean lowBatStop = intent.getBooleanExtra(
                    EXTRA_AUTO_STOP_LOW_BATTERY,
                    prefs.getBoolean(PREF_AUTO_STOP_LOW_BATTERY, true));
            startOrSwitch(net, validateDb, inboundP2p, mode, wifiOnly, lowBatStop);
        }
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public void onDestroy() {
        long gen = generation.incrementAndGet();
        unregisterPowerReceivers();
        unregisterNetworkCallback();
        terminateActiveProcess(gen);
        releaseLocks();
        BurstSyncCoordinator.setForegroundActive(false);
        BurstSyncCoordinator.detachService(this);
        wakePoller();
        coordinator.shutdownNow();
        super.onDestroy();
    }

    public void addListener(StatusListener listener) {
        synchronized (listeners) {
            if (!listeners.contains(listener)) {
                listeners.add(listener);
            }
        }
        listener.onStatusChanged(snapshot);
        wakePoller();
    }

    public void removeListener(StatusListener listener) {
        synchronized (listeners) {
            listeners.remove(listener);
        }
    }

    public NodeStatusSnapshot getSnapshot() {
        return snapshot;
    }

    public PowerMode getEffectivePowerMode() {
        return effectivePowerMode;
    }

    public boolean isSystemPowerSaveActive() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        return pm != null && pm.isPowerSaveMode();
    }

    public void onBackgroundBurstCompleted(NodeNetwork net) {
        if (activeProcess == null && BurstSyncCoordinator.isBurstArmed(this) && requestedPowerMode.isBurst) {
            publishSnapshot(BurstSyncCoordinator.loadSleepingBurstSnapshot(getFilesDir(), net));
        }
    }

    public void updatePowerPreferences(PowerMode mode, boolean wifiOnly, boolean lowBatStop) {
        PowerMode prevRequested = requestedPowerMode;
        boolean prevUnmetered = unmeteredOnly;
        requestedPowerMode = mode != null ? mode : PowerMode.BURST;
        effectivePowerMode = resolveEffectivePowerMode(requestedPowerMode);
        unmeteredOnly = wifiOnly;
        autoStopLowBattery = lowBatStop;
        if (requestedPowerMode.isBurst) {
            if (prevUnmetered != unmeteredOnly && BurstSyncCoordinator.isBurstArmed(this)) {
                BurstSyncCoordinator.schedulePeriodicBurst(this, unmeteredOnly);
            }
            if (!prevRequested.isBurst && snapshot.state.isActive()) {
                startOrSwitch(activeTarget, false, activeInboundP2p, requestedPowerMode, unmeteredOnly, autoStopLowBattery);
                return;
            }
        } else {
            BurstSyncCoordinator.setBurstArmed(this, false, activeTarget);
            BurstSyncCoordinator.cancelPeriodicBurst(this);
            if (prevRequested.isBurst && snapshot.state.isActive()) {
                startOrSwitch(activeTarget, false, activeInboundP2p, requestedPowerMode, unmeteredOnly, autoStopLowBattery);
                return;
            }
        }
        if (activeProcess != null) {
            syncPowerLocks(effectivePowerMode, snapshot.synced);
            wakePoller();
            if (prevRequested != requestedPowerMode) {
                appendLog("Power mode set to "
                        + requestedPowerMode.displayName
                        + ". Locks and polling updated; restart node to resize P2P workers.");
            }
            if (unmeteredOnly && !isActiveNetworkUnmetered()) {
                handleNetworkChanged(false);
            }
        } else if (pausedForMeteredNetwork && (!unmeteredOnly || isActiveNetworkUnmetered())) {
            handleNetworkChanged(true);
        }
    }

    public String getRecentLogs() {
        synchronized (stateLock) {
            StringBuilder sb = new StringBuilder(logRing.size() * 96);
            for (String line : logRing) {
                sb.append(line).append('\n');
            }
            return sb.toString();
        }
    }

    public void clearLogs() {
        synchronized (stateLock) {
            logRing.clear();
        }
        notifyLogAppended();
    }

    public void startOrSwitch(
            final NodeNetwork target,
            final boolean validateDb,
            final boolean inboundP2p,
            final PowerMode mode,
            final boolean wifiOnly,
            final boolean lowBatStop) {
        final long gen = generation.incrementAndGet();
        activeTarget = target;
        activeInboundP2p = inboundP2p;
        requestedPowerMode = mode != null ? mode : PowerMode.BURST;
        effectivePowerMode = resolveEffectivePowerMode(requestedPowerMode);
        unmeteredOnly = wifiOnly;
        autoStopLowBattery = lowBatStop;
        pausedForMeteredNetwork = false;
        screenInteractive = queryScreenInteractive();
        BurstSyncCoordinator.setForegroundActive(true);
        if (effectivePowerMode.isBurst) {
            BurstSyncCoordinator.setBurstArmed(this, true, target);
        } else {
            BurstSyncCoordinator.setBurstArmed(this, false, target);
            BurstSyncCoordinator.cancelPeriodicBurst(this);
        }
        enterForeground("Starting " + target.displayName + " (" + effectivePowerMode.displayName + ")");
        registerPowerReceivers();
        registerNetworkCallback();
        publishSnapshot(new NodeStatusSnapshot(
                NodeLifecycleState.PROVISIONING,
                target,
                target.metricsPort,
                false,
                0L,
                0L,
                0L,
                0,
                "",
                "Preparing " + target.displayName + " configuration",
                "",
                System.currentTimeMillis()));

        coordinator.submit(new Runnable() {
            @Override
            public void run() {
                runLifecycleStart(gen, target, validateDb, inboundP2p, effectivePowerMode);
            }
        });
    }

    public void stopNode() {
        final long gen = generation.incrementAndGet();
        final NodeNetwork currentNet = snapshot.activeNetwork;
        pausedForMeteredNetwork = false;
        BurstSyncCoordinator.setBurstArmed(this, false, currentNet);
        BurstSyncCoordinator.cancelPeriodicBurst(this);
        publishSnapshot(new NodeStatusSnapshot(
                NodeLifecycleState.STOPPING,
                currentNet,
                currentNet.metricsPort,
                false,
                snapshot.epoch,
                snapshot.blockHeight,
                snapshot.slot,
                0,
                snapshot.tipHash,
                "Stopping " + currentNet.displayName + " cleanly",
                "",
                System.currentTimeMillis()));
        wakePoller();
        coordinator.submit(new Runnable() {
            @Override
            public void run() {
                unregisterNetworkCallback();
                unregisterPowerReceivers();
                terminateActiveProcess(gen);
                BurstSyncCoordinator.abortBackgroundBurstIfRunning();
                releaseLocks();
                if (generation.get() == gen) {
                    appendLog("Stopped " + currentNet.displayName + " node.");
                    publishSnapshot(NodeStatusSnapshot.idle(currentNet));
                    leaveForeground();
                }
            }
        });
    }

    private void runLifecycleStart(
            long gen,
            NodeNetwork target,
            boolean validateDb,
            boolean inboundP2p,
            PowerMode mode) {
        terminateActiveProcess(gen);
        BurstSyncCoordinator.abortBackgroundBurstIfRunning();
        releaseLocks();
        if (generation.get() != gen) {
            return;
        }

        if (unmeteredOnly && !isActiveNetworkUnmetered()) {
            pausedForMeteredNetwork = true;
            String waitMsg = "Waiting for unmetered Wi-Fi";
            publishSnapshot(new NodeStatusSnapshot(
                    NodeLifecycleState.PROVISIONING,
                    target,
                    target.metricsPort,
                    false,
                    0L,
                    0L,
                    0L,
                    0,
                    "",
                    waitMsg,
                    "",
                    System.currentTimeMillis()));
            updateNotification(waitMsg, true);
            appendLog("Paused start: unmetered Wi-Fi only is enabled.");
            return;
        }
        pausedForMeteredNetwork = false;

        File filesDir = getFilesDir();
        File cfgDir = NodeStorageManager.configDir(filesDir, target);
        File dbDir = NodeStorageManager.databaseDir(filesDir, target);
        File burstDir = NodeStorageManager.burstDir(filesDir, target);
        File sockFile = NodeStorageManager.socketFile(filesDir, target);
        NodeStorageManager.recoverInterruptedSwapIfAny(filesDir, target);

        try {
            NodeStorageManager.provisionBundledConfigs(this, target);
        } catch (IOException e) {
            failStart(gen, target, "Config provisioning failed: " + e.getMessage());
            return;
        }

        if (mode.isBurst && NodeStorageManager.isDatabaseInitialized(dbDir)
                && NodeStorageManager.needsMithrilFastForward(filesDir, target, System.currentTimeMillis())) {
            publishSnapshot(new NodeStatusSnapshot(
                    NodeLifecycleState.BOOTSTRAPPING_MITHRIL,
                    target,
                    target.metricsPort,
                    false,
                    0L,
                    0L,
                    0L,
                    0,
                    "",
                    "Fast-forwarding " + target.displayName + " via Mithril",
                    "",
                    System.currentTimeMillis()));
            BurstSyncCoordinator.runMithrilFastForwardIfStale(
                    this,
                    target,
                    new BurstSyncCoordinator.BurstLogger() {
                        @Override
                        public void log(String line) {
                            appendLog(line);
                        }
                    },
                    new BurstSyncCoordinator.CancelCheck() {
                        @Override
                        public boolean isCancelled() {
                            return generation.get() != gen;
                        }
                    },
                    new BurstSyncCoordinator.ProcessSink() {
                        @Override
                        public void onProcessStarted(Process proc) {
                            synchronized (stateLock) {
                                if (generation.get() != gen) {
                                    proc.destroy();
                                    return;
                                }
                                activeProcess = proc;
                            }
                        }

                        @Override
                        public void onProcessFinished(Process proc) {
                            synchronized (stateLock) {
                                if (activeProcess == proc) {
                                    activeProcess = null;
                                }
                            }
                        }
                    });
            if (generation.get() != gen) {
                return;
            }
        }

        boolean initialized = NodeStorageManager.isDatabaseInitialized(dbDir);
        if (!initialized) {
            long avail = NodeStorageManager.availableBytes(filesDir);
            if (avail > 0L && avail < target.minFreeBytes) {
                failStart(
                        gen,
                        target,
                        "Need at least "
                                + NodeStorageManager.formatBytes(target.minFreeBytes)
                                + " free storage for "
                                + target.displayName
                                + " (have "
                                + NodeStorageManager.formatBytes(avail)
                                + ")");
                return;
            }
        }

        if (sockFile.exists() && !sockFile.delete()) {
            appendLog("Warning: could not remove stale socket " + sockFile.getAbsolutePath());
        }

        File binary = new File(getApplicationInfo().nativeLibraryDir, "libaorta.so");
        if (!binary.isFile() || !binary.canExecute()) {
            failStart(gen, target, "Executable missing or not runnable at " + binary.getAbsolutePath());
            return;
        }

        effectivePowerMode = resolveEffectivePowerMode(mode);
        syncPowerLocks(effectivePowerMode, false);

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
        boolean bindInbound = inboundP2p && !effectivePowerMode.isBurst;
        cmd.add("--host-addr");
        cmd.add(bindInbound ? "0.0.0.0" : "127.0.0.1");
        cmd.add("--port");
        cmd.add(bindInbound ? "3001" : "0");
        cmd.add("--metrics-addr");
        cmd.add("127.0.0.1:" + target.metricsPort);
        cmd.add("--power-profile");
        cmd.add(effectivePowerMode.nativeProfileSlug);
        if (effectivePowerMode.isBurst) {
            cmd.add("--burst-sync");
            cmd.add("--burst-snapshot-dir");
            cmd.add(burstDir.getAbsolutePath());
            cmd.add("--burst-timeout-secs");
            cmd.add("180");
        }
        cmd.add("--log-level");
        cmd.add("info");
        cmd.add("--log-format");
        cmd.add("json");
        if (!initialized) {
            cmd.add("--mithril-bootstrap");
            cmd.add("--mithril-network");
            cmd.add(target.slug);
            cmd.add("--mithril-recent-chunks");
            cmd.add("2");
        }
        if (validateDb) {
            cmd.add("--validate-db");
            getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                    .edit()
                    .putBoolean(PREF_VALIDATE_NEXT, false)
                    .apply();
        }

        NodeLifecycleState launchState = initialized
                ? NodeLifecycleState.STARTING_RUNTIME
                : NodeLifecycleState.BOOTSTRAPPING_MITHRIL;
        String launchMsg = initialized
                ? "Starting " + target.displayName + " (" + effectivePowerMode.displayName + ")"
                : "Bootstrapping " + target.displayName + " via Mithril";
        publishSnapshot(new NodeStatusSnapshot(
                launchState,
                target,
                target.metricsPort,
                false,
                0L,
                0L,
                0L,
                0,
                "",
                launchMsg,
                "",
                System.currentTimeMillis()));
        updateNotification(launchMsg, true);
        appendLog("Launching "
                + target.displayName
                + " (magic="
                + target.networkMagic
                + ", port="
                + target.metricsPort
                + ", power="
                + effectivePowerMode.slug
                + ")");

        Process proc;
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(NodeStorageManager.networkRoot(filesDir, target));
            pb.redirectErrorStream(true);
            proc = pb.start();
        } catch (IOException e) {
            releaseLocks();
            failStart(gen, target, "Failed to launch libaorta.so: " + e.getMessage());
            return;
        }

        synchronized (stateLock) {
            if (generation.get() != gen) {
                proc.destroy();
                return;
            }
            activeProcess = proc;
        }

        startLogReaderThread(gen, target, proc);
        startMetricsPollThread(gen, target, proc);
    }

    private void handleBatteryChanged(Intent intent) {
        if (!autoStopLowBattery || activeProcess == null) {
            return;
        }
        int status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
        boolean charging = status == BatteryManager.BATTERY_STATUS_CHARGING
                || status == BatteryManager.BATTERY_STATUS_FULL;
        if (charging) {
            return;
        }
        int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
        if (level < 0 || scale <= 0) {
            return;
        }
        int pct = (level * 100) / scale;
        if (pct < LOW_BATTERY_THRESHOLD_PCT) {
            final long gen = generation.incrementAndGet();
            final NodeNetwork currentNet = activeTarget;
            final String reason = "Paused: battery at " + pct + "% (unplugged)";
            appendLog(reason);
            pausedForMeteredNetwork = false;
            BurstSyncCoordinator.setBurstArmed(this, false, currentNet);
            BurstSyncCoordinator.cancelPeriodicBurst(this);
            coordinator.submit(new Runnable() {
                @Override
                public void run() {
                    unregisterNetworkCallback();
                    unregisterPowerReceivers();
                    terminateActiveProcess(gen);
                    BurstSyncCoordinator.abortBackgroundBurstIfRunning();
                    releaseLocks();
                    if (generation.get() == gen) {
                        publishSnapshot(new NodeStatusSnapshot(
                                NodeLifecycleState.STOPPED,
                                currentNet,
                                currentNet.metricsPort,
                                false,
                                snapshot.epoch,
                                snapshot.blockHeight,
                                snapshot.slot,
                                0,
                                snapshot.tipHash,
                                reason,
                                "",
                                System.currentTimeMillis()));
                        leaveForeground();
                    }
                }
            });
        }
    }

    private void handleNetworkChanged(boolean isUnmetered) {
        if (!foregroundActive || !unmeteredOnly) {
            return;
        }
        if (!isUnmetered && activeProcess != null && !pausedForMeteredNetwork) {
            final long gen = generation.incrementAndGet();
            final NodeNetwork currentNet = activeTarget;
            pausedForMeteredNetwork = true;
            appendLog("Metered network detected; pausing node until Wi-Fi reconnects.");
            coordinator.submit(new Runnable() {
                @Override
                public void run() {
                    terminateActiveProcess(gen);
                    releaseLocks();
                    if (generation.get() == gen) {
                        String waitMsg = "Waiting for unmetered Wi-Fi";
                        publishSnapshot(new NodeStatusSnapshot(
                                NodeLifecycleState.PROVISIONING,
                                currentNet,
                                currentNet.metricsPort,
                                false,
                                snapshot.epoch,
                                snapshot.blockHeight,
                                snapshot.slot,
                                0,
                                snapshot.tipHash,
                                waitMsg,
                                "",
                                System.currentTimeMillis()));
                        updateNotification(waitMsg, true);
                    }
                }
            });
            return;
        }
        if (isUnmetered && pausedForMeteredNetwork && activeProcess == null) {
            final long gen = generation.incrementAndGet();
            final NodeNetwork target = activeTarget;
            final boolean inbound = activeInboundP2p;
            final PowerMode mode = resolveEffectivePowerMode(requestedPowerMode);
            pausedForMeteredNetwork = false;
            appendLog("Unmetered Wi-Fi restored; resuming " + target.displayName + ".");
            coordinator.submit(new Runnable() {
                @Override
                public void run() {
                    runLifecycleStart(gen, target, false, inbound, mode);
                }
            });
        }
    }

    private void startLogReaderThread(final long gen, final NodeNetwork target, final Process proc) {
        Thread reader = new Thread(new Runnable() {
            @Override
            public void run() {
                String lastLine = "";
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        lastLine = line;
                        appendLog(line);
                        if (generation.get() == gen && snapshot.state != NodeLifecycleState.RUNNING) {
                            String shortMsg = summarizeStartupLine(line, target);
                            if (shortMsg != null) {
                                publishSnapshot(new NodeStatusSnapshot(
                                        snapshot.state,
                                        target,
                                        target.metricsPort,
                                        false,
                                        snapshot.epoch,
                                        snapshot.blockHeight,
                                        snapshot.slot,
                                        snapshot.peers,
                                        snapshot.tipHash,
                                        shortMsg,
                                        "",
                                        System.currentTimeMillis()));
                                updateNotification(shortMsg, true);
                            }
                        }
                    }
                } catch (IOException e) {
                    if (generation.get() == gen) {
                        appendLog("Log stream closed: " + e.getMessage());
                    }
                }

                int exitCode = -1;
                try {
                    exitCode = proc.waitFor();
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }

                synchronized (stateLock) {
                    if (activeProcess == proc) {
                        activeProcess = null;
                    }
                }
                if (generation.get() == gen) {
                    unregisterNetworkCallback();
                    unregisterPowerReceivers();
                    releaseLocks();
                    if (exitCode == 0) {
                        if (effectivePowerMode.isBurst && BurstSyncCoordinator.isBurstArmed(AortaNodeService.this)) {
                            BurstSyncCoordinator.recordBurstSyncNow(AortaNodeService.this);
                            BurstSyncCoordinator.schedulePeriodicBurst(AortaNodeService.this, unmeteredOnly);
                            appendLog(target.displayName + " burst complete; sockets closed (radio asleep).");
                            publishSnapshot(BurstSyncCoordinator.loadSleepingBurstSnapshot(getFilesDir(), target));
                        } else {
                            appendLog(target.displayName + " exited cleanly (code 0).");
                            publishSnapshot(NodeStatusSnapshot.idle(target));
                        }
                    } else {
                        String detail = lastLine.isEmpty()
                                ? "Process exited with code " + exitCode
                                : "Exit " + exitCode + ": " + trimText(lastLine, 160);
                        appendLog(detail);
                        publishSnapshot(new NodeStatusSnapshot(
                                NodeLifecycleState.ERROR,
                                target,
                                target.metricsPort,
                                false,
                                snapshot.epoch,
                                snapshot.blockHeight,
                                snapshot.slot,
                                0,
                                snapshot.tipHash,
                                target.displayName + " stopped with error",
                                detail,
                                System.currentTimeMillis()));
                    }
                    leaveForeground();
                }
            }
        }, "aorta-log-reader-" + gen);
        reader.setDaemon(true);
        reader.start();
    }

    private void startMetricsPollThread(final long gen, final NodeNetwork target, final Process proc) {
        Thread poller = new Thread(new Runnable() {
            @Override
            public void run() {
                String urlStr = "http://127.0.0.1:" + target.metricsPort + "/api/status";
                while (generation.get() == gen && proc.isAlive()) {
                    try {
                        NodeStatusSnapshot parsed = fetchStatus(urlStr, target);
                        if (parsed != null && generation.get() == gen) {
                            boolean syncChanged = parsed.synced != snapshot.synced;
                            publishSnapshot(parsed);
                            syncPowerLocks(effectivePowerMode, parsed.synced);
                            String title = "Aorta " + target.displayName
                                    + " | #" + parsed.blockHeight
                                    + " | " + parsed.peers + " peers";
                            updateNotification(title, syncChanged);
                        }
                    } catch (Exception ignored) {
                    }
                    long delayMs = computeNextPollDelayMs();
                    if (!waitForNextPoll(delayMs)) {
                        break;
                    }
                }
            }
        }, "aorta-metrics-poll-" + gen);
        poller.setDaemon(true);
        poller.start();
    }

    private long computeNextPollDelayMs() {
        PowerMode mode = effectivePowerMode;
        if (!screenInteractive) {
            return snapshot.synced ? SCREEN_OFF_SYNCED_POLL_MS : SCREEN_OFF_SYNCING_POLL_MS;
        }
        return hasListeners() ? mode.uiPollMs : mode.bgScreenOnPollMs;
    }

    private boolean waitForNextPoll(long delayMs) {
        synchronized (pollMonitor) {
            try {
                pollMonitor.wait(Math.max(1000L, delayMs));
                return true;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    private void wakePoller() {
        synchronized (pollMonitor) {
            pollMonitor.notifyAll();
        }
    }

    private NodeStatusSnapshot fetchStatus(String urlStr, NodeNetwork target) throws IOException {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(1500);
            conn.setReadTimeout(1500);
            conn.setUseCaches(false);
            if (conn.getResponseCode() != 200) {
                return null;
            }
            String body = readAll(conn.getInputStream());
            JSONObject obj = new JSONObject(body);
            boolean syncing = obj.optInt("syncing", 0) != 0;
            long epoch = obj.optLong("epoch_num", 0L);
            long block = obj.optLong("block_num", 0L);
            long slot = obj.optLong("slot_num", 0L);
            int peers = obj.optInt("connected_peers", 0);
            String tipHash = obj.optString("tip_hash", "");
            String msg = syncing ? "Syncing tip" : "Following tip";
            return new NodeStatusSnapshot(
                    NodeLifecycleState.RUNNING,
                    target,
                    target.metricsPort,
                    !syncing,
                    epoch,
                    block,
                    slot,
                    peers,
                    tipHash,
                    msg,
                    "",
                    System.currentTimeMillis());
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(2048);
        byte[] buf = new byte[2048];
        int n;
        while ((n = in.read(buf)) != -1) {
            out.write(buf, 0, n);
        }
        return out.toString(StandardCharsets.UTF_8.name());
    }

    private static String summarizeStartupLine(String line, NodeNetwork target) {
        if (line.contains("mithril bootstrap verified")) {
            return target.displayName + " Mithril snapshot verified";
        }
        if (line.contains("mithril")) {
            return trimText(line, 100);
        }
        if (line.contains("listening on NtC") || line.contains("serving Web Dashboard")) {
            return target.displayName + " dashboard ready";
        }
        return null;
    }

    private static String trimText(String s, int maxLen) {
        if (s.length() <= maxLen) {
            return s;
        }
        return s.substring(0, maxLen) + "...";
    }

    private void failStart(long gen, NodeNetwork target, String error) {
        appendLog("ERROR: " + error);
        if (generation.get() == gen) {
            unregisterNetworkCallback();
            unregisterPowerReceivers();
            publishSnapshot(new NodeStatusSnapshot(
                    NodeLifecycleState.ERROR,
                    target,
                    target.metricsPort,
                    false,
                    0L,
                    0L,
                    0L,
                    0,
                    "",
                    "Unable to start " + target.displayName,
                    error,
                    System.currentTimeMillis()));
            leaveForeground();
        }
    }

    private void terminateActiveProcess(long expectedGen) {
        Process proc;
        synchronized (stateLock) {
            proc = activeProcess;
            activeProcess = null;
        }
        if (proc == null) {
            return;
        }
        appendLog("Sending SIGTERM to Aorta process.");
        proc.destroy();
        try {
            boolean exited = proc.waitFor(STOP_WAIT_SECONDS, TimeUnit.SECONDS);
            if (!exited) {
                appendLog("Process did not exit within " + STOP_WAIT_SECONDS + "s; forcing termination.");
                proc.destroyForcibly();
                proc.waitFor(3L, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            proc.destroyForcibly();
        }
        if (generation.get() != expectedGen) {
            return;
        }
    }

    private PowerMode resolveEffectivePowerMode(PowerMode requested) {
        if (requested == PowerMode.BALANCED && isSystemPowerSaveActive()) {
            return PowerMode.ECO;
        }
        return requested;
    }

    private boolean queryScreenInteractive() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        return pm == null || pm.isInteractive();
    }

    private boolean isActiveNetworkUnmetered() {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) {
            return true;
        }
        Network active = cm.getActiveNetwork();
        if (active == null) {
            return false;
        }
        NetworkCapabilities caps = cm.getNetworkCapabilities(active);
        return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
    }

    private void registerPowerReceivers() {
        if (receiversRegistered) {
            return;
        }
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
        filter.addAction(Intent.ACTION_BATTERY_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(powerReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(powerReceiver, filter);
        }
        receiversRegistered = true;
    }

    private void unregisterPowerReceivers() {
        if (!receiversRegistered) {
            return;
        }
        try {
            unregisterReceiver(powerReceiver);
        } catch (IllegalArgumentException ignored) {
        }
        receiversRegistered = false;
    }

    private void registerNetworkCallback() {
        if (networkCallbackRegistered) {
            return;
        }
        ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) {
            return;
        }
        try {
            cm.registerDefaultNetworkCallback(networkCallback);
            networkCallbackRegistered = true;
        } catch (Exception ignored) {
        }
    }

    private void unregisterNetworkCallback() {
        if (!networkCallbackRegistered) {
            return;
        }
        ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm != null) {
            try {
                cm.unregisterNetworkCallback(networkCallback);
            } catch (IllegalArgumentException ignored) {
            }
        }
        networkCallbackRegistered = false;
    }

    private void syncPowerLocks(PowerMode mode, boolean isSynced) {
        boolean needCpu;
        boolean needWifi;
        if (mode == PowerMode.ECO || mode == PowerMode.BURST) {
            needCpu = !isSynced;
            needWifi = false;
        } else if (mode == PowerMode.BALANCED) {
            needCpu = !(isSystemPowerSaveActive() && isSynced);
            needWifi = false;
        } else {
            needCpu = true;
            needWifi = true;
        }
        synchronized (lockMonitor) {
            if (needCpu) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                if (pm != null && cpuWakeLock == null) {
                    cpuWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "org.aorta.node:cpu");
                    cpuWakeLock.setReferenceCounted(false);
                }
                if (cpuWakeLock != null && !cpuWakeLock.isHeld()) {
                    cpuWakeLock.acquire(CPU_WAKE_TIMEOUT_MS);
                }
            } else if (cpuWakeLock != null) {
                if (cpuWakeLock.isHeld()) {
                    cpuWakeLock.release();
                }
                cpuWakeLock = null;
            }

            if (needWifi) {
                WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                if (wm != null && wifiLock == null) {
                    wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "org.aorta.node:wifi");
                    wifiLock.setReferenceCounted(false);
                }
                if (wifiLock != null && !wifiLock.isHeld()) {
                    wifiLock.acquire();
                }
            } else if (wifiLock != null) {
                if (wifiLock.isHeld()) {
                    wifiLock.release();
                }
                wifiLock = null;
            }
        }
    }

    private void releaseLocks() {
        synchronized (lockMonitor) {
            if (cpuWakeLock != null) {
                if (cpuWakeLock.isHeld()) {
                    cpuWakeLock.release();
                }
                cpuWakeLock = null;
            }
            if (wifiLock != null) {
                if (wifiLock.isHeld()) {
                    wifiLock.release();
                }
                wifiLock = null;
            }
        }
    }

    private boolean hasListeners() {
        synchronized (listeners) {
            return !listeners.isEmpty();
        }
    }

    private void appendLog(String line) {
        synchronized (stateLock) {
            if (logRing.size() >= LOG_RING_CAPACITY) {
                logRing.pollFirst();
            }
            logRing.addLast(line);
        }
        if (hasListeners()) {
            notifyLogAppended();
        }
    }

    private void publishSnapshot(NodeStatusSnapshot next) {
        snapshot = next;
        List<StatusListener> copy;
        synchronized (listeners) {
            copy = new ArrayList<>(listeners);
        }
        for (StatusListener listener : copy) {
            listener.onStatusChanged(next);
        }
    }

    private void notifyLogAppended() {
        List<StatusListener> copy;
        synchronized (listeners) {
            copy = new ArrayList<>(listeners);
        }
        for (StatusListener listener : copy) {
            listener.onLogAppended();
        }
    }

    private void ensureNotificationChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID,
                "Aorta node runtime",
                NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("Status and stop controls for the local Aorta Cardano node");
        nm.createNotificationChannel(ch);
    }

    private Notification buildNotification(String text) {
        Intent openIntent = new Intent(this, MainActivity.class);
        PendingIntent contentPi = PendingIntent.getActivity(
                this,
                0,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent stopIntent = new Intent(this, AortaNodeService.class);
        stopIntent.setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(
                this,
                1,
                stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle("Aorta Node")
                .setContentText(text)
                .setContentIntent(contentPi)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "Stop", stopPi).build())
                .build();
    }

    private void enterForeground(String text) {
        Notification notif = buildNotification(text);
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notif);
        }
        foregroundActive = true;
        lastNotificationText = text;
        lastNotificationUnixMs = System.currentTimeMillis();
    }

    private void updateNotification(String text, boolean force) {
        if (!foregroundActive || text == null || text.equals(lastNotificationText)) {
            return;
        }
        long nowMs = System.currentTimeMillis();
        if (!force && (!screenInteractive || (nowMs - lastNotificationUnixMs) < NOTIFICATION_THROTTLE_MS)) {
            return;
        }
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(NOTIFICATION_ID, buildNotification(text));
            lastNotificationText = text;
            lastNotificationUnixMs = nowMs;
        }
    }

    private void leaveForeground() {
        if (!foregroundActive) {
            return;
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        foregroundActive = false;
        BurstSyncCoordinator.setForegroundActive(false);
        lastNotificationText = "";
        stopSelf();
    }
}
