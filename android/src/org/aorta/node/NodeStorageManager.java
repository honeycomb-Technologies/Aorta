package org.aorta.node;

import android.content.Context;
import android.content.res.AssetManager;
import android.os.StatFs;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;

public final class NodeStorageManager {
    private NodeStorageManager() {
    }

    public static File networkRoot(File filesDir, NodeNetwork net) {
        return new File(new File(filesDir, "net"), net.slug);
    }

    public static File configDir(File filesDir, NodeNetwork net) {
        return new File(networkRoot(filesDir, net), "cfg");
    }

    public static File databaseDir(File filesDir, NodeNetwork net) {
        return new File(networkRoot(filesDir, net), "db");
    }

    public static File rebootstrapDatabaseDir(File filesDir, NodeNetwork net) {
        return new File(networkRoot(filesDir, net), "db.rebootstrap");
    }

    public static File prevDatabaseDir(File filesDir, NodeNetwork net) {
        return new File(networkRoot(filesDir, net), "db.prev");
    }

    public static File burstDir(File filesDir, NodeNetwork net) {
        return new File(networkRoot(filesDir, net), "burst");
    }

    public static File burstDashboardFile(File filesDir, NodeNetwork net) {
        return new File(burstDir(filesDir, net), "dashboard.html");
    }

    public static File burstStatusFile(File filesDir, NodeNetwork net) {
        return new File(burstDir(filesDir, net), "status.json");
    }

    public static File socketFile(File filesDir, NodeNetwork net) {
        return new File(networkRoot(filesDir, net), "node.socket");
    }

    public static void provisionBundledConfigs(Context ctx, NodeNetwork net) throws IOException {
        File cfgDir = configDir(ctx.getFilesDir(), net);
        if (!cfgDir.exists() && !cfgDir.mkdirs()) {
            throw new IOException("Unable to create config directory " + cfgDir.getAbsolutePath());
        }
        File dbDir = databaseDir(ctx.getFilesDir(), net);
        if (!dbDir.exists() && !dbDir.mkdirs()) {
            throw new IOException("Unable to create database directory " + dbDir.getAbsolutePath());
        }
        AssetManager assets = ctx.getAssets();
        String assetRoot = "networks/" + net.slug;
        String[] entries = assets.list(assetRoot);
        if (entries == null || entries.length == 0) {
            throw new IOException("No bundled configuration assets for " + net.slug);
        }
        for (String name : entries) {
            File target = new File(cfgDir, name);
            if (target.isFile() && target.length() > 0L) {
                continue;
            }
            copyAssetAtomically(assets, assetRoot + "/" + name, target);
        }
    }

    private static void copyAssetAtomically(AssetManager assets, String assetPath, File dest)
            throws IOException {
        File tmp = new File(dest.getParentFile(), dest.getName() + ".tmp");
        byte[] buffer = new byte[16384];
        try (InputStream in = assets.open(assetPath);
             FileOutputStream out = new FileOutputStream(tmp)) {
            int n;
            while ((n = in.read(buffer)) != -1) {
                out.write(buffer, 0, n);
            }
            out.getFD().sync();
        } catch (IOException e) {
            if (tmp.exists()) {
                tmp.delete();
            }
            throw e;
        }
        if (dest.exists() && !dest.delete()) {
            tmp.delete();
            throw new IOException("Failed to replace " + dest.getAbsolutePath());
        }
        if (!tmp.renameTo(dest)) {
            tmp.delete();
            throw new IOException("Failed to move temp asset into " + dest.getAbsolutePath());
        }
    }

    public static boolean isDatabaseInitialized(File dbDir) {
        if (dbDir == null || !dbDir.isDirectory()) {
            return false;
        }
        File mithrilDir = new File(dbDir, "mithril");
        if (new File(mithrilDir, "state.json").isFile()
                || new File(mithrilDir, "full_snapshot.cbor").isFile()
                || new File(mithrilDir, "consensus_snapshot.cbor").isFile()) {
            return true;
        }
        File immDir = new File(dbDir, "immutable");
        if (hasRegularNonTmpFile(immDir) || hasRegularNonTmpFile(new File(immDir, "chunks"))) {
            return true;
        }
        File volDir = new File(dbDir, "volatile");
        return hasRegularNonTmpFile(volDir) || hasRegularNonTmpFile(new File(volDir, "blocks"));
    }

    private static boolean hasRegularNonTmpFile(File dir) {
        if (!dir.isDirectory()) {
            return false;
        }
        File[] children = dir.listFiles();
        if (children == null) {
            return false;
        }
        for (File child : children) {
            if (child.isFile() && !child.getName().endsWith(".tmp")) {
                return true;
            }
        }
        return false;
    }

    public static long computeDirectoryBytes(File dir) {
        if (dir == null || !dir.exists()) {
            return 0L;
        }
        if (dir.isFile()) {
            return dir.length();
        }
        File[] children = dir.listFiles();
        if (children == null) {
            return 0L;
        }
        long total = 0L;
        for (File child : children) {
            total += computeDirectoryBytes(child);
        }
        return total;
    }

    public static long availableBytes(File dir) {
        File probe = dir != null ? dir : new File("/");
        while (!probe.exists() && probe.getParentFile() != null) {
            probe = probe.getParentFile();
        }
        try {
            StatFs statFs = new StatFs(probe.getAbsolutePath());
            return statFs.getAvailableBytes();
        } catch (IllegalArgumentException e) {
            return 0L;
        }
    }

    public static long lastDatabaseActivityMs(File filesDir, NodeNetwork net) {
        File dbDir = databaseDir(filesDir, net);
        long maxMs = 0L;
        File[] candidates = {
            burstStatusFile(filesDir, net),
            new File(dbDir, "index.sqlite"),
            new File(new File(dbDir, "mithril"), "state.json")
        };
        for (File candidate : candidates) {
            if (candidate.isFile()) {
                long m = candidate.lastModified();
                if (m > maxMs) {
                    maxMs = m;
                }
            }
        }
        return maxMs;
    }

    public static boolean needsMithrilFastForward(File filesDir, NodeNetwork net, long nowMs) {
        if (!isDatabaseInitialized(databaseDir(filesDir, net))) {
            return false;
        }
        long lastMs = lastDatabaseActivityMs(filesDir, net);
        return lastMs > 0L && nowMs > lastMs && (nowMs - lastMs) >= net.mithrilFastForwardAgeMs;
    }

    public static void recoverInterruptedSwapIfAny(File filesDir, NodeNetwork net) {
        File dbDir = databaseDir(filesDir, net);
        File prevDir = prevDatabaseDir(filesDir, net);
        File rebootDir = rebootstrapDatabaseDir(filesDir, net);
        if (!isDatabaseInitialized(dbDir) && prevDir.isDirectory() && isDatabaseInitialized(prevDir)) {
            try {
                if (dbDir.exists()) {
                    deleteRecursive(dbDir);
                }
            } catch (IOException ignored) {
            }
            prevDir.renameTo(dbDir);
        } else if (prevDir.exists()) {
            try {
                deleteRecursive(prevDir);
            } catch (IOException ignored) {
            }
        }
        if (rebootDir.exists()) {
            try {
                deleteRecursive(rebootDir);
            } catch (IOException ignored) {
            }
        }
    }

    public static void swapRebootstrappedDatabase(File filesDir, NodeNetwork net) throws IOException {
        File dbDir = databaseDir(filesDir, net);
        File rebootDir = rebootstrapDatabaseDir(filesDir, net);
        File prevDir = prevDatabaseDir(filesDir, net);
        if (!rebootDir.isDirectory() || !isDatabaseInitialized(rebootDir)) {
            throw new IOException("Rebootstrapped database is missing or incomplete");
        }
        if (prevDir.exists()) {
            deleteRecursive(prevDir);
        }
        if (dbDir.exists() && !dbDir.renameTo(prevDir)) {
            throw new IOException("Failed to rotate existing ChainDB to backup path");
        }
        if (!rebootDir.renameTo(dbDir)) {
            if (prevDir.exists()) {
                prevDir.renameTo(dbDir);
            }
            throw new IOException("Failed to move rebootstrapped ChainDB into place");
        }
        if (prevDir.exists()) {
            try {
                deleteRecursive(prevDir);
            } catch (IOException ignored) {
            }
        }
    }

    public static void resetNetworkDatabase(File filesDir, NodeNetwork net) throws IOException {
        File dbDir = databaseDir(filesDir, net);
        if (dbDir.exists()) {
            deleteRecursive(dbDir);
        }
        File rebootDir = rebootstrapDatabaseDir(filesDir, net);
        if (rebootDir.exists()) {
            deleteRecursive(rebootDir);
        }
        File prevDir = prevDatabaseDir(filesDir, net);
        if (prevDir.exists()) {
            deleteRecursive(prevDir);
        }
        File bDir = burstDir(filesDir, net);
        if (bDir.exists()) {
            deleteRecursive(bDir);
        }
        File sock = socketFile(filesDir, net);
        if (sock.exists()) {
            sock.delete();
        }
        if (!dbDir.mkdirs()) {
            throw new IOException("Unable to recreate database directory " + dbDir.getAbsolutePath());
        }
    }

    public static void deleteRecursive(File target) throws IOException {
        if (!target.exists()) {
            return;
        }
        if (target.isDirectory()) {
            File[] children = target.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursive(child);
                }
            }
        }
        if (!target.delete()) {
            throw new IOException("Unable to delete " + target.getAbsolutePath());
        }
    }

    public static String formatBytes(long bytes) {
        if (bytes >= 1024L * 1024L * 1024L) {
            return String.format(Locale.US, "%.2f GiB", bytes / (1024.0 * 1024.0 * 1024.0));
        }
        if (bytes >= 1024L * 1024L) {
            return String.format(Locale.US, "%.1f MiB", bytes / (1024.0 * 1024.0));
        }
        if (bytes >= 1024L) {
            return String.format(Locale.US, "%.0f KiB", bytes / 1024.0);
        }
        return bytes + " B";
    }
}
