package com.phonelauncher.agent;

import java.io.OutputStream;
import java.lang.instrument.Instrumentation;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.MemoryUsage;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.Charset;
import java.util.List;

/**
 * Sends heap and GC totals to the launcher every 500 ms over a loopback TCP socket, reconnecting with
 * backoff while the game runs. Agent args: {@code port=<port>,token=<token>}. Never throws into the game.
 */
public final class StatsAgent implements Runnable {
    static final long INTERVAL_MS = 500;
    static long MIN_BACKOFF_MS = 500;
    static long MAX_BACKOFF_MS = 30_000;
    private static final Charset ASCII = Charset.forName("US-ASCII");

    private final int port;
    private final String token;

    StatsAgent(int port, String token) {
        this.port = port;
        this.token = token;
    }

    public static void premain(String args, Instrumentation inst) {
        try {
            StatsAgent agent = fromArgs(args);
            if (agent == null) return;
            Thread t = new Thread(agent, "phonelauncher-stats");
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY);
            t.start();
        } catch (Throwable ignored) {
        }
    }

    public static void agentmain(String args, Instrumentation inst) {
        premain(args, inst);
    }

    static StatsAgent fromArgs(String args) {
        if (args == null) return null;
        int port = -1;
        String token = null;
        for (String part : args.split(",")) {
            int eq = part.indexOf('=');
            if (eq <= 0) continue;
            String key = part.substring(0, eq).trim();
            String value = part.substring(eq + 1).trim();
            if (key.equals("port")) {
                try {
                    port = Integer.parseInt(value);
                } catch (NumberFormatException e) {
                    return null;
                }
            } else if (key.equals("token")) {
                token = value;
            }
        }
        if (port <= 0 || port > 65535 || token == null || token.isEmpty()) return null;
        return new StatsAgent(port, token);
    }

    @Override
    public void run() {
        long backoff = MIN_BACKOFF_MS;
        while (true) {
            try {
                Socket socket = connect();
                if (socket != null) {
                    backoff = MIN_BACKOFF_MS;
                    send(socket);
                }
            } catch (InterruptedException e) {
                return;
            } catch (Throwable ignored) {
                // The launcher side hung up or isn't listening; try again later while the game runs.
            }
            try {
                Thread.sleep(backoff);
            } catch (InterruptedException e) {
                return;
            }
            backoff = Math.min(backoff * 2, MAX_BACKOFF_MS);
        }
    }

    private Socket connect() {
        Socket socket = new Socket();
        try {
            socket.setTcpNoDelay(true);
            socket.connect(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 2000);
            return socket;
        } catch (Throwable e) {
            closeQuietly(socket);
            return null;
        }
    }

    private void send(Socket socket) throws Exception {
        try {
            OutputStream out = socket.getOutputStream();
            out.write(AgentProtocol.hello(token).getBytes(ASCII));
            out.flush();
            MemoryMXBean memory = ManagementFactory.getMemoryMXBean();
            List<GarbageCollectorMXBean> collectors = ManagementFactory.getGarbageCollectorMXBeans();
            while (true) {
                out.write(sampleLine(memory, collectors).getBytes(ASCII));
                out.flush();
                Thread.sleep(INTERVAL_MS);
            }
        } finally {
            closeQuietly(socket);
        }
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (Throwable ignored) {
        }
    }

    static String sampleLine(MemoryMXBean memory, List<GarbageCollectorMXBean> collectors) {
        long used = -1, committed = -1, max = -1;
        try {
            MemoryUsage heap = memory.getHeapMemoryUsage();
            used = heap.getUsed();
            committed = heap.getCommitted();
            max = heap.getMax();
        } catch (Throwable ignored) {
        }
        long count = -1, time = -1;
        for (GarbageCollectorMXBean gc : collectors) {
            try {
                long c = gc.getCollectionCount();
                if (c >= 0) count = (count < 0 ? 0 : count) + c;
                long t = gc.getCollectionTime();
                if (t >= 0) time = (time < 0 ? 0 : time) + t;
            } catch (Throwable ignored) {
            }
        }
        return AgentProtocol.sample(System.nanoTime(), used, committed, max, count, time);
    }
}
