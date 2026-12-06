package com.phonelauncher.boot;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * The game JVM's main class. Runs {@code args[0]}'s main with the remaining arguments, after putting the access
 * token in place of {@link #TOKEN_MARKER}. The token comes through a pipe whose descriptor is in the
 * {@code pl.tokenFd} property, so it never appears on the JVM command line, which crash logs print.
 * Built for Java 8, so it runs on every bundled runtime.
 */
public final class Boot {
    public static final String TOKEN_MARKER = "${pl_access_token}";
    /** Appended to the thread dump request's path for the file that says the game drew its first frame. */
    public static final String DONE_SUFFIX = ".done";

    private Boot() {}

    public static void main(String[] args) throws Throwable {
        if (args.length == 0) throw new IllegalArgumentException("Boot needs the real main class as its first argument");
        LegacySkins.install();
        String fd = System.getProperty("pl.tokenFd");
        System.clearProperty("pl.tokenFd");
        watchThreadDumpRequests(System.getProperty("pl.threadDump"));
        String token = null;
        String[] rest = new String[args.length - 1];
        for (int i = 1; i < args.length; i++) {
            if (args[i].contains(TOKEN_MARKER)) {
                if (token == null) token = readToken(fd);
                rest[i - 1] = args[i].replace(TOKEN_MARKER, token);
            } else {
                rest[i - 1] = args[i];
            }
        }
        Class<?> main = Class.forName(args[0], false, ClassLoader.getSystemClassLoader());
        Method m = main.getMethod("main", String[].class);
        try {
            m.invoke(null, (Object) rest);
        } catch (InvocationTargetException e) {
            throw e.getCause() != null ? e.getCause() : e;
        }
    }

    /**
     * Prints every thread's stack to stderr, which the launcher keeps as the game output, each time the file at
     * {@code path} appears, then deletes it. The launcher asks for this before it stops a game that drew no frame or
     * went quiet. Writing {@code path + DONE_SUFFIX} ends the watch.
     */
    static Thread watchThreadDumpRequests(String path) {
        if (path == null || path.isEmpty()) return null;
        final File request = new File(path);
        final File done = new File(path + DONE_SUFFIX);
        Thread watcher = new Thread(new Runnable() {
            @Override
            public void run() {
                while (!done.exists()) {
                    try {
                        Thread.sleep(250);
                    } catch (InterruptedException e) {
                        return;
                    }
                    if (request.isFile()) {
                        dumpThreads(System.err);
                        request.delete();
                    }
                }
            }
        }, "pl-thread-dump");
        watcher.setDaemon(true);
        watcher.start();
        return watcher;
    }

    static void dumpThreads(PrintStream out) {
        StringBuilder b = new StringBuilder("PhoneLauncher: thread dump\n");
        for (Map.Entry<Thread, StackTraceElement[]> e : Thread.getAllStackTraces().entrySet()) {
            Thread t = e.getKey();
            b.append('"').append(t.getName()).append("\" ").append(t.getState()).append(t.isDaemon() ? " daemon" : "").append('\n');
            for (StackTraceElement f : e.getValue()) b.append("    at ").append(f).append('\n');
        }
        out.print(b);
        out.flush();
    }

    /** The token from the pipe; offline players get "0" from the launcher. Missing or empty stops the launch. */
    static String readToken(String fd) {
        if (fd == null || fd.isEmpty()) throw new IllegalStateException("PhoneLauncher boot: no access token pipe (pl.tokenFd)");
        String token;
        try (InputStream in = new FileInputStream("/proc/self/fd/" + Integer.parseInt(fd))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            token = new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("PhoneLauncher boot: could not read the access token: " + e, e);
        }
        if (token.isEmpty()) throw new IllegalStateException("PhoneLauncher boot: the access token pipe was empty");
        return token;
    }
}
