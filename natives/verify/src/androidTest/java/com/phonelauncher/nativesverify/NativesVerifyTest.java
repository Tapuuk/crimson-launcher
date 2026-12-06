package com.phonelauncher.nativesverify;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.res.AssetManager;
import android.util.Log;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Runs with android:pageSizeCompat="disabled". Runtimes under files/rt/ and controls under files/oldlibs/ are pushed
 * by natives/verify/run.sh; names ending in "-old" are the 4 KB originals and must fail, everything else must work.
 */
@RunWith(AndroidJUnit4.class)
public class NativesVerifyTest {
    private static final String TAG = "NativesVerify";
    private final Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();

    @Test
    public void pageSizeIs16k() {
        assertEquals(16384L, Dl.pageSize());
    }

    @Test
    public void apkLibrariesLoad() throws Exception {
        List<String> names = new ArrayList<>();
        try (ZipFile apk = new ZipFile(ctx.getApplicationInfo().sourceDir)) {
            for (Enumeration<? extends ZipEntry> e = apk.entries(); e.hasMoreElements(); ) {
                String n = e.nextElement().getName();
                if (n.startsWith("lib/arm64-v8a/") && n.endsWith(".so")) names.add(n.substring(n.lastIndexOf('/') + 1));
            }
        }
        Collections.sort(names);
        assertFalse(names.isEmpty());
        List<String> failures = new ArrayList<>();
        for (String n : names) {
            String err = Dl.open(n);
            Log.i(TAG, "apk " + n + ": " + (err == null ? "OK" : err));
            if (err != null) failures.add(n + ": " + err);
        }
        assertTrue(String.join("\n", failures), failures.isEmpty());
    }

    @Test
    public void lwjglNativesLoad() throws Exception {
        AssetManager assets = ctx.getAssets();
        List<String> failures = new ArrayList<>();
        int count = 0;
        for (String dir : assets.list("")) {
            if (!dir.startsWith("lwjgl-")) continue;
            File target = new File(ctx.getFilesDir(), "lwjgl/" + dir);
            target.mkdirs();
            for (String so : assets.list(dir + "/arm64-v8a")) {
                File f = new File(target, so);
                copy(assets.open(dir + "/arm64-v8a/" + so), f);
                String err = Dl.open(f.getAbsolutePath());
                Log.i(TAG, dir + "/" + so + ": " + (err == null ? "OK" : err));
                count++;
                if (err != null) failures.add(dir + "/" + so + ": " + err);
            }
        }
        assertTrue("no LWJGL natives in assets", count > 0);
        assertTrue(String.join("\n", failures), failures.isEmpty());
    }

    @Test
    public void runtimesRun() throws Exception {
        File[] homes = new File(ctx.getFilesDir(), "rt").listFiles();
        assertTrue("no runtimes pushed", homes != null && homes.length > 0);
        List<String> failures = new ArrayList<>();
        int checked = 0;
        for (File home : homes) {
            if (home.getName().endsWith("-old")) continue;
            checked++;
            String jvmErr = Dl.open(libJvm(home).getAbsolutePath());
            Log.i(TAG, home.getName() + " dlopen libjvm.so: " + (jvmErr == null ? "OK" : jvmErr));
            if (jvmErr != null) failures.add(home.getName() + " libjvm.so: " + jvmErr);
            Run r = javaVersion(home);
            Log.i(TAG, home.getName() + " java -version exit " + r.exit + ":\n" + r.output);
            if (r.exit != 0 || !r.output.contains("version \"")) failures.add(home.getName() + " java -version exit " + r.exit + ": " + r.output);
        }
        assertTrue("no rebuilt runtimes pushed", checked > 0);
        assertTrue(String.join("\n", failures), failures.isEmpty());
    }

    /** The 4 KB originals must fail here, which shows this process really runs without page size compat. */
    @Test
    public void originalsFail() throws Exception {
        int checked = 0;
        File[] old = new File(ctx.getFilesDir(), "oldlibs").listFiles();
        if (old != null) {
            for (File f : old) {
                String err = Dl.open(f.getAbsolutePath());
                Log.i(TAG, "old " + f.getName() + ": " + (err == null ? "LOADED" : err));
                assertTrue("4 KB original loaded: " + f.getName(), err != null);
                checked++;
            }
        }
        File[] homes = new File(ctx.getFilesDir(), "rt").listFiles();
        if (homes != null) {
            for (File home : homes) {
                if (!home.getName().endsWith("-old")) continue;
                Run r = javaVersion(home);
                Log.i(TAG, home.getName() + " java -version exit " + r.exit + ":\n" + r.output);
                assertTrue("4 KB runtime ran: " + home.getName(), r.exit != 0);
                checked++;
            }
        }
        assertTrue("no controls pushed", checked > 0);
    }

    private static File libJvm(File home) {
        File modern = new File(home, "lib/server/libjvm.so");
        return modern.isFile() ? modern : new File(home, "lib/aarch64/server/libjvm.so");
    }

    private static final class Run {
        final int exit;
        final String output;

        Run(int exit, String output) {
            this.exit = exit;
            this.output = output;
        }
    }

    private static Run javaVersion(File home) throws Exception {
        String lib = home + "/lib";
        String a64 = home + "/lib/aarch64";
        String ld = String.join(":", lib, lib + "/server", lib + "/jli", a64, a64 + "/server", a64 + "/jli");
        // An exec'd process gets heap pointer tagging, which the app turns off. Java 8's Parallel and
        // Serial GCs then abort encoding a tagged address in inline allocation; G1 doesn't use it.
        ProcessBuilder pb = new ProcessBuilder(home + "/bin/java", "-XX:+UseG1GC", "-version").redirectErrorStream(true);
        Map<String, String> env = pb.environment();
        env.put("LD_LIBRARY_PATH", ld);
        env.put("JAVA_HOME", home.getAbsolutePath());
        Process p = pb.start();
        byte[] out = readAll(p.getInputStream());
        if (!p.waitFor(120, TimeUnit.SECONDS)) {
            p.destroyForcibly();
            return new Run(-1, "timeout");
        }
        return new Run(p.exitValue(), new String(out, StandardCharsets.UTF_8));
    }

    private static byte[] readAll(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
        return b.toByteArray();
    }

    private static void copy(InputStream in, File to) throws Exception {
        try (InputStream i = in; OutputStream o = new FileOutputStream(to)) {
            byte[] buf = new byte[65536];
            for (int n; (n = i.read(buf)) > 0; ) o.write(buf, 0, n);
        }
    }
}
