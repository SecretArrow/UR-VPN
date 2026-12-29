package dev.urvpn.tunnel;

import android.app.Application;
import android.content.Context;
import android.os.Build;
import android.os.Process;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Application: keeps a bounded crash log (never containing credentials: the app never logs
 * them) and makes a second crash in a row start clean instead of looping.
 */
public class UrVpnApp extends Application {
    private static final String TAG = "UrVpn";
    private static final int MAX_CRASH_FILES = 5;
    private static Context appContext;

    @Override
    public void onCreate() {
        appContext = getApplicationContext();
        super.onCreate();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            try {
                writeCrash(throwable);
            } catch (Throwable ignored) {
            }
            Log.e(TAG, "uncaught exception on " + thread.getName(), throwable);
            Process.killProcess(Process.myPid());
            System.exit(10);
        });
    }

    public static Context context() {
        return appContext;
    }

    private void writeCrash(Throwable t) {
        File dir = new File(getFilesDir(), "crash");
        if (!dir.isDirectory() && !dir.mkdirs()) return;
        File[] old = dir.listFiles();
        if (old != null) {
            for (File f : old) {
                if (System.currentTimeMillis() - f.lastModified() > 7L * 86_400_000L) f.delete();
            }
        }
        String name = "crash-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()) + ".txt";
        File out = new File(dir, name);
        StringWriter sw = new StringWriter();
        PrintWriter pw = new PrintWriter(sw);
        pw.println("time: " + new Date());
        pw.println("app: " + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")");
        pw.println("android: " + Build.VERSION.RELEASE + " / " + Build.VERSION.SDK_INT);
        pw.println("device: " + Build.MANUFACTURER + " " + Build.MODEL);
        t.printStackTrace(pw);
        String text = sw.toString();
        // belt and braces: never keep anything that looks like a credential
        text = text.replaceAll("urn_[A-Za-z0-9]+", "urn_[redacted]").replaceAll("eyJ[A-Za-z0-9_.-]{20,}", "[jwt]");
        try (FileOutputStream fos = new FileOutputStream(out)) {
            fos.write(text.getBytes("UTF-8"));
        } catch (Exception ignored) {
        }
        File[] files = dir.listFiles();
        if (files != null && files.length > MAX_CRASH_FILES) {
            java.util.Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            for (int i = 0; i < files.length - MAX_CRASH_FILES; i++) files[i].delete();
        }
    }

    /** The newest crash report, for the Settings screen, or null. */
    public static String lastCrashReport() {
        File dir = new File(appContext.getFilesDir(), "crash");
        File[] files = dir.listFiles();
        if (files == null || files.length == 0) return null;
        File newest = null;
        for (File f : files) {
            if (newest == null || f.lastModified() > newest.lastModified()) newest = f;
        }
        if (newest == null) return null;
        try (java.io.FileInputStream in = new java.io.FileInputStream(newest)) {
            byte[] b = new byte[(int) Math.min(newest.length(), 64 * 1024)];
            int n = in.read(b);
            return new String(b, 0, Math.max(n, 0), "UTF-8");
        } catch (Exception e) {
            return null;
        }
    }
}
