package dev.urvpn.tunnel.core;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * The installation's private state in the no-backup files directory, following the embed
 * contract: one UUID "instance-id" created on first run and kept for the life of the
 * installation, and the SDK log directory.
 */
public final class InstallationState {
    private final File dir;

    public InstallationState(Context context) {
        dir = new File(context.getNoBackupFilesDir(), "embed");
    }

    public static InstallationState get(Context c) {
        return new InstallationState(c.getApplicationContext());
    }

    private void ensureDir() throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("cannot create state directory");
        }
        dir.setReadable(false, false);
        dir.setReadable(true, true);
        dir.setWritable(false, false);
        dir.setWritable(true, true);
        dir.setExecutable(false, false);
        dir.setExecutable(true, true);
    }

    /** The installation id, created once. Throws only when no storage is available. */
    public synchronized String instanceId() throws IOException {
        ensureDir();
        File f = new File(dir, "instance-id");
        String existing = readTrimmed(f);
        if (isValidUuid(existing)) return existing;
        String id = UUID.randomUUID().toString();
        writeAtomic(f, id);
        return id;
    }

    public File logDir() throws IOException {
        ensureDir();
        File logs = new File(dir, "logs");
        if (!logs.isDirectory() && !logs.mkdirs()) throw new IOException("cannot create log directory");
        return logs;
    }

    public static boolean isValidUuid(String s) {
        if (s == null || s.length() != 36) return false;
        try {
            UUID u = UUID.fromString(s);
            return u.toString().equals(s);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static String readTrimmed(File f) {
        if (!f.isFile() || f.length() > 256) return null;
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int n = in.read(b);
            return new String(b, 0, Math.max(n, 0), StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return null;
        }
    }

    private static void writeAtomic(File f, String text) throws IOException {
        File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.flush();
            out.getFD().sync();
        }
        if (!tmp.renameTo(f)) {
            tmp.delete();
            throw new IOException("cannot save state");
        }
    }
}
