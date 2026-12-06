package com.phonelauncher.agent;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import org.junit.Test;

public class StatsAgentTest {
    @Test
    public void parsesArgs() {
        StatsAgent agent = StatsAgent.fromArgs("port=4242,token=abc");
        assertNotNull(agent);
        assertNull(StatsAgent.fromArgs(null));
        assertNull(StatsAgent.fromArgs("port=x,token=abc"));
        assertNull(StatsAgent.fromArgs("port=4242"));
        assertNull(StatsAgent.fromArgs("port=70000,token=abc"));
    }

    @Test
    public void sampleLineHasAllFields() {
        String line = StatsAgent.sampleLine(ManagementFactory.getMemoryMXBean(), ManagementFactory.getGarbageCollectorMXBeans());
        assertTrue(line.endsWith("\n"));
        String[] parts = line.trim().split(" ");
        assertEquals(1 + AgentProtocol.SAMPLE_FIELDS, parts.length);
        assertEquals(AgentProtocol.SAMPLE, parts[0]);
        assertTrue(Long.parseLong(parts[2]) > 0);
    }

    @Test
    public void sendsHelloThenSamplesAndReconnectsAfterHangUp() throws Exception {
        StatsAgent.MIN_BACKOFF_MS = 50;
        ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
        server.setSoTimeout(10_000);
        try {
            Thread t = new Thread(new StatsAgent(server.getLocalPort(), "tok"));
            t.setDaemon(true);
            t.start();
            for (int round = 0; round < 2; round++) {
                Socket client = server.accept();
                BufferedReader in = new BufferedReader(new InputStreamReader(client.getInputStream(), "US-ASCII"));
                assertEquals("PLAGENT 1 tok", in.readLine());
                assertTrue(in.readLine().startsWith("S "));
                client.close();
            }
            assertTrue(t.isAlive());
            t.interrupt();
        } finally {
            server.close();
            StatsAgent.MIN_BACKOFF_MS = 500;
        }
    }

    @Test
    public void keepsRetryingWhileNobodyListens() throws Exception {
        StatsAgent.MIN_BACKOFF_MS = 20;
        StatsAgent.MAX_BACKOFF_MS = 40;
        ServerSocket probe = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
        int port = probe.getLocalPort();
        probe.close();
        try {
            Thread t = new Thread(new StatsAgent(port, "tok"));
            t.setDaemon(true);
            t.start();
            Thread.sleep(300);
            ServerSocket server = new ServerSocket(port, 1, InetAddress.getByName("127.0.0.1"));
            server.setSoTimeout(10_000);
            try {
                Socket client = server.accept();
                BufferedReader in = new BufferedReader(new InputStreamReader(client.getInputStream(), "US-ASCII"));
                assertEquals("PLAGENT 1 tok", in.readLine());
                client.close();
            } finally {
                server.close();
            }
            t.interrupt();
        } finally {
            StatsAgent.MIN_BACKOFF_MS = 500;
            StatsAgent.MAX_BACKOFF_MS = 30_000;
        }
    }

    @Test
    public void premainNeverThrows() {
        StatsAgent.premain("garbage", null);
        StatsAgent.premain(null, null);
    }
}
