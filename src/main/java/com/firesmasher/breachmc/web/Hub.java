package com.firesmasher.breachmc.web;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * ========================================================================
 * Hub
 * ========================================================================
 *
 * Central console state: output buffer, live subscribers, server
 * status and the stdin of the running Endstone process.
 *
 * Project : BreachMC
 * Author  : firesmasher-c6
 * License : MIT
 * ========================================================================
 */
public final class Hub {
    private static final Hub INSTANCE = new Hub();
    private static final int CAP = 300_000;

    public record Event(String name, String data) {}

    public static final class Sub {
        public final BlockingQueue<Event> queue = new LinkedBlockingQueue<>(4000);
        public final AtomicBoolean dead = new AtomicBoolean();
    }

    private final StringBuilder buf = new StringBuilder();
    private final List<Sub> subs = new CopyOnWriteArrayList<>();
    private final Object stdinLock = new Object();
    private volatile Process proc;
    private volatile OutputStream stdin;
    private volatile String status = "installing";
    private volatile long startedAt;
    private final AtomicBoolean restart = new AtomicBoolean();

    private Hub() {}

    public static Hub get() { return INSTANCE; }

    public synchronized void feed(String s) {
        if (s == null || s.isEmpty()) return;
        buf.append(s);
        if (buf.length() > CAP) {
            int cut = buf.length() - CAP;
            int nl = buf.indexOf("\n", cut);
            buf.delete(0, nl >= 0 ? nl + 1 : cut);
        }
        publish(new Event("log", com.firesmasher.breachmc.util.Json.write(s, false)));
    }

    public synchronized String snapshot() { return buf.toString(); }

    public synchronized Sub subscribe() {
        Sub s = new Sub();
        s.queue.offer(new Event("history", com.firesmasher.breachmc.util.Json.write(buf.toString(), false)));
        s.queue.offer(statusEvent());
        subs.add(s);
        return s;
    }

    public void unsubscribe(Sub s) { subs.remove(s); }

    public void publish(Event e) {
        for (Sub s : subs) {
            if (!s.queue.offer(e)) {
                s.dead.set(true);
                subs.remove(s);
            }
        }
    }

    private Event statusEvent() {
        return new Event("status", com.firesmasher.breachmc.util.Json.write(
                java.util.Map.of("status", status, "startedAt", startedAt), false));
    }

    public String status() { return status; }
    public long startedAt() { return startedAt; }
    public Process process() { return proc; }

    public void setStatus(String st) {
        if (st.equals(status)) return;
        status = st;
        publish(statusEvent());
    }

    public void attach(Process p) {
        proc = p;
        stdin = p.getOutputStream();
        startedAt = System.currentTimeMillis();
        setStatus("starting");
    }

    public void detach() {
        proc = null;
        stdin = null;
        startedAt = 0;
        setStatus("offline");
    }

    public boolean running() {
        Process p = proc;
        return p != null && p.isAlive();
    }

    /** Writes raw bytes to the server's stdin (used by the real console and the web console). */
    public boolean write(byte[] b, int off, int len) {
        OutputStream o = stdin;
        if (o == null) return false;
        synchronized (stdinLock) {
            try {
                o.write(b, off, len);
                o.flush();
                return true;
            } catch (IOException e) {
                return false;
            }
        }
    }

    public boolean command(String cmd) {
        byte[] b = (cmd + "\n").getBytes(StandardCharsets.UTF_8);
        return running() && write(b, 0, b.length);
    }

    public void requestRestart() { restart.set(true); }
    public boolean consumeRestart() { return restart.getAndSet(false); }
}
