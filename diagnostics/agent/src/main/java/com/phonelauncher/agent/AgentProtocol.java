package com.phonelauncher.agent;

/**
 * Line protocol from the agent to the launcher, ASCII, one line per message, '\n' terminated.
 *
 * <pre>
 * PLAGENT &lt;version&gt; &lt;token&gt;
 * S &lt;monoNanos&gt; &lt;heapUsed&gt; &lt;heapCommitted&gt; &lt;heapMax&gt; &lt;gcCount&gt; &lt;gcTimeMs&gt;
 * </pre>
 *
 * The hello line comes first. Every number is a decimal long; -1 means unknown.
 */
public final class AgentProtocol {
    public static final int VERSION = 1;
    public static final String HELLO = "PLAGENT";
    public static final String SAMPLE = "S";
    public static final int SAMPLE_FIELDS = 6;

    private AgentProtocol() {}

    public static String hello(String token) {
        return HELLO + " " + VERSION + " " + token + "\n";
    }

    public static String sample(long monoNanos, long heapUsed, long heapCommitted, long heapMax, long gcCount, long gcTimeMs) {
        StringBuilder sb = new StringBuilder(96);
        sb.append(SAMPLE)
            .append(' ').append(monoNanos)
            .append(' ').append(heapUsed)
            .append(' ').append(heapCommitted)
            .append(' ').append(heapMax)
            .append(' ').append(gcCount)
            .append(' ').append(gcTimeMs)
            .append('\n');
        return sb.toString();
    }
}
