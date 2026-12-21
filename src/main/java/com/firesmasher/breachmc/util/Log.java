package com.firesmasher.breachmc.util;

import org.fusesource.jansi.Ansi;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

import static org.fusesource.jansi.Ansi.ansi;

/**
 * ========================================================================
 * Log
 * ========================================================================
 *
 * Console output. Colored INFO / OK / WARN / ERROR lines, step
 * headers and the startup banner. NO_COLOR=1 turns colors off.
 *
 * Project : BreachMC
 * Author  : firesmasher-c6
 * License : MIT
 * ========================================================================
 */
public final class Log {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");

    private static volatile java.util.function.Consumer<String> sink;

    private Log() {}

    /** Receives every line this class prints (with colors), used by the web console. */
    public static void sink(java.util.function.Consumer<String> c) { sink = c; }

    private static void tee(String s) {
        java.util.function.Consumer<String> c = sink;
        if (c != null) c.accept(s);
    }

    private static String accent(String s) { return ansi().bold().fgRgb(168, 85, 247).a(s).reset().toString(); }
    private static String color(Ansi.Color c, String s) { return ansi().bold().fg(c).a(s).reset().toString(); }
    private static String gray(String s) { return ansi().fgBrightBlack().a(s).reset().toString(); }

    private static synchronized void out(String level, String msg) {
        String line = gray(LocalTime.now().format(TIME)) + " " + accent("BreachMC") + " " + level + " " + msg;
        System.out.println(line);
        System.out.flush();
        tee(line + "\n");
    }

    public static void info(String m)  { out(color(Ansi.Color.CYAN, "INFO "), m); }
    public static void ok(String m)    { out(color(Ansi.Color.GREEN, "OK   "), m); }
    public static void warn(String m)  { out(color(Ansi.Color.YELLOW, "WARN "), m); }
    public static void error(String m) { out(color(Ansi.Color.RED, "ERROR"), m); }

    public static synchronized void step(int i, int n, String title) {
        String line = accent("[" + i + "/" + n + "] ") + ansi().bold().a(title).reset();
        System.out.println();
        System.out.println(line);
        System.out.flush();
        tee("\n" + line + "\n");
    }

    public static synchronized void banner(String version) {
        String[] art = {
                " ____                      _     __  __  ____",
                "| __ ) _ __ ___  __ _  ___| |__ |  \\/  |/ ___|",
                "|  _ \\| '__/ _ \\/ _` |/ __| '_ \\| |\\/| | |",
                "| |_) | | |  __/ (_| | (__| | | | |  | | |___",
                "|____/|_|  \\___|\\__,_|\\___|_| |_|_|  |_|\\____|"
        };
        StringBuilder sb = new StringBuilder("\n");
        for (String l : art) sb.append(accent(l)).append('\n');
        sb.append(gray("  Endstone installer & launcher  -  v" + version)).append('\n');
        System.out.print(sb);
        System.out.flush();
        tee(sb.toString());
    }
}
