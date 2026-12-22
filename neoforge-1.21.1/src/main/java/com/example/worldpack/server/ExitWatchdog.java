package com.example.worldpack.server;

import com.example.worldpack.WorldPackMod;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Makes sure a server WorldPack stopped for a pack switch actually goes away.
 *
 * <h2>Why this exists at all</h2>
 *
 * <p>A pack switch is a restart: the plan is written, the server stops, and whatever supervises it
 * starts it again with the new mod set. Every part of that depends on the process <em>ending</em>. A
 * shutdown that wedges does not degrade the feature, it strands the machine - the panel still reads
 * "running", the supervisor never restarts anything, and the operator's only move is to kill it by
 * hand.
 *
 * <p>That is not hypothetical. A shutdown can hang inside {@code ServerLevel.close()}, which blocks
 * on the chunk-IO mailbox draining, and it can hang after the shutdown finishes if any mod left a
 * non-daemon thread running. Neither is WorldPack's bug to fix, and neither is something WorldPack
 * can see inside of - but both turn a switch into a dead server, so it is WorldPack's problem.
 *
 * <h2>What it does, and what it refuses to do</h2>
 *
 * <p>It is armed only when <b>WorldPack itself</b> stopped the server for a switch. An ordinary
 * {@code /stop} is left alone: a slow save on a big world is normal, and a mod that force-exits
 * somebody else's shutdown is a worse mod than one that occasionally hangs.
 *
 * <p>The timer thread is a <b>daemon</b>, which is the whole safety argument. If the shutdown
 * completes normally the JVM exits and this thread dies with it, having done nothing and said
 * nothing. It can only ever fire in a process that has already refused to end.
 *
 * <p>The wait is deliberately generous, because the failure it guards against is indistinguishable
 * from a very slow save right up until it is not. The default is minutes, not seconds, and the
 * comparison to make is not "halt versus a clean exit" - it is "halt after a stated timeout versus
 * an operator killing it by hand at a moment nobody chose".
 *
 * <h2>It says why, every time</h2>
 *
 * <p>Before halting it dumps the stack of every thread still keeping the JVM alive. A hang that
 * force-exits silently is a hang nobody ever fixes; this way the next occurrence arrives already
 * diagnosed, in the server's own log, without anybody having to catch it live with {@code jstack}.
 * That log is the actual point of this class - the halt is just what stops the bleeding.
 *
 * <p>This is the same shape as {@code ServerWatchdog}, which answers a hung tick with
 * {@code System.exit} and a {@code Runtime.halt} behind it. The difference is that this one runs
 * <em>after</em> the save has been asked for, and reports rather than only killing.
 */
public final class ExitWatchdog {

    /** Threads whose stacks are worth printing even though they are daemons. */
    private static final String SERVER_THREAD = "Server thread";

    /** How often the wait actually wakes up. Short, so the shortcut below can be noticed. */
    private static final int TICK_SECONDS = 5;

    /**
     * How long to keep waiting once the shutdown itself has plainly finished.
     *
     * <p>The generous timeout exists because a slow save is indistinguishable from a hang. Once the
     * server thread has gone that stops being true: the world is written, the shutdown returned,
     * and anything still running is a thread nobody stopped. Waiting the remaining two and a half
     * minutes for that is waiting for something that cannot happen, so the wait collapses to this.
     */
    private static final int GRACE_SECONDS = 15;

    /** How often the leaked threads are sampled, once there is nothing else running to disturb. */
    private static final int SAMPLE_MILLIS = 250;

    /**
     * Package prefixes that never identify anybody.
     *
     * <p>A parked pool thread's stack is entirely JDK, which is why the first version of this dump
     * could name the thread and not its owner. Frames outside this list are the ones worth keeping.
     */
    private static final List<String> ANONYMOUS = List.of(
            "java.", "javax.", "jdk.", "sun.", "com.sun.", "com.example.worldpack.");

    /**
     * The most recent identifiable frame seen on each leaked thread, by thread id.
     *
     * <p>Written by the watchdog thread and read by it, so no synchronisation. Never cleared: the
     * process is on its way out by the time anything reads it.
     */
    private static final Map<Long, String> SEEN_RUNNING = new HashMap<>();

    private ExitWatchdog() {
    }

    /**
     * Arms the timer, if the operator has not turned it off.
     *
     * @param seconds how long to wait after the shutdown was asked for; {@code 0} disables it
     */
    public static void arm(int seconds) {
        if (seconds <= 0) {
            WorldPackMod.LOGGER.debug("Exit watchdog disabled (forceExitAfterSeconds = {}).",
                    seconds);
            return;
        }

        // Said before the wait, not after it. A shutdown that wedges produces no output at all,
        // so without this line the operator watches a silent console for three minutes with no way
        // to tell a slow save from a dead process - and the honest reaction to that is to kill it
        // by hand, which throws away the thread dump that would have explained the whole thing.
        WorldPackMod.LOGGER.info("If this shutdown wedges, WorldPack will dump every thread and "
                + "force the exit in {}s. Let it run - that dump is what identifies the mod "
                + "responsible.", seconds);

        Thread t = new Thread(() -> {
            try {
                if (!countDown(seconds)) return;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            // Reaching here at all means the JVM outlived a shutdown it was asked to perform: a
            // daemon thread cannot run in a process that has exited.
            report(seconds);
            Runtime.getRuntime().halt(0);
        }, "worldpack-exit-watchdog");

        // Daemon, or this class would itself become the bug it exists to catch.
        t.setDaemon(true);
        t.start();
    }

    /** How often to say the wait is still a wait, rather than a hang in the watchdog itself. */
    private static final int HEARTBEAT_SECONDS = 30;

    /**
     * Waits, saying so periodically, and cuts the wait short once it becomes pointless.
     *
     * <p>The heartbeat exists because the failure it is waiting for is <em>silent</em>: the server
     * thread is parked inside a mod's shutdown handler and nothing else writes to the log. An
     * operator with no output cannot distinguish "saving a large world" from "wedged forever" from
     * "WorldPack has also died", and every second of that silence makes killing the process by hand
     * more reasonable - which loses the dump.
     *
     * <p>The shortcut is the other half. The long timeout is entirely about not interrupting a save,
     * and the moment the <b>server thread has gone</b> there is no save to interrupt - it finished,
     * the shutdown returned, and what is left is a leaked thread that will still be there in three
     * minutes. So the deadline collapses to {@link #GRACE_SECONDS}. A three-minute stall becomes a
     * half-minute one for the case that turns out to be the common one.
     *
     * @return true when the deadline elapsed
     */
    private static boolean countDown(int seconds) throws InterruptedException {
        int deadline = seconds;
        boolean saveFinished = false;

        for (int waited = 0; waited < deadline; waited += TICK_SECONDS) {
            int slice = Math.min(TICK_SECONDS, deadline - waited);
            // Sampling only after the save is done. Before that the server thread is legitimately
            // busy writing chunks, and a watchdog that walks every stack four times a second while
            // that happens is a watchdog making the thing it is measuring slower.
            if (saveFinished) sampleFor(slice);
            else Thread.sleep(slice * 1000L);

            int elapsed = Math.min(waited + TICK_SECONDS, deadline);

            if (!saveFinished && !running(SERVER_THREAD)) {
                saveFinished = true;
                int shortened = Math.min(deadline, elapsed + GRACE_SECONDS);
                if (shortened < deadline) {
                    deadline = shortened;
                    WorldPackMod.LOGGER.warn("The server thread has gone, so the world is saved and "
                            + "the shutdown itself completed. Something else is holding the JVM "
                            + "open, and waiting will not change that - watching what it does, then "
                            + "dumping threads and forcing the exit in {}s.", deadline - elapsed);
                }
            }

            int left = deadline - elapsed;
            if (left > 0 && elapsed % HEARTBEAT_SECONDS == 0) {
                WorldPackMod.LOGGER.warn("The server has still not exited. Forcing it in {}s, with "
                        + "a full thread dump first.", left);
            }
        }
        return true;
    }

    /**
     * Sleeps, watching the non-daemon threads for any moment they are actually doing something.
     *
     * <p>This is the answer to the one thing the dump could not say. A leaked pool thread is parked
     * in {@code DelayedWorkQueue.take}, and that stack is pure JDK - it names the thread and never
     * its owner, because the owner's code is not on the stack while it waits. But a pool is usually
     * leaked with a <em>periodic</em> task still scheduled, and every time that task fires the mod's
     * own frames appear for a few milliseconds.
     *
     * <p>So the wait is spent looking. Four samples a second across the grace period catches
     * anything on a period of a second or two, which is what monitoring and polling tasks - the kind
     * that get left running - normally use. Nothing is caught if the pool is genuinely idle, and
     * that is reported honestly rather than guessed at.
     *
     * <p>{@code Thread.getAllStackTraces} rather than {@code ThreadMXBean}: it gives daemon status
     * and stacks in one call, and the process is doing nothing else by now.
     */
    // Thread.getId() rather than threadId(), for the reason given on nonDaemonIds().
    @SuppressWarnings("deprecation")
    private static void sampleFor(int seconds) throws InterruptedException {
        long until = System.nanoTime() + seconds * 1_000_000_000L;
        while (System.nanoTime() < until) {
            Thread.sleep(SAMPLE_MILLIS);
            try {
                for (Map.Entry<Thread, StackTraceElement[]> entry
                        : Thread.getAllStackTraces().entrySet()) {
                    Thread thread = entry.getKey();
                    if (thread == null || thread.isDaemon()) continue;
                    String frame = identifiable(entry.getValue());
                    if (frame != null) SEEN_RUNNING.put(thread.getId(), frame);
                }
            } catch (RuntimeException e) {
                // Sampling is a bonus on top of the dump. Losing it must not cost the halt.
                return;
            }
        }
    }

    /** The outermost frame belonging to nobody's runtime, or null when the stack is all JDK. */
    private static String identifiable(StackTraceElement[] stack) {
        if (stack == null) return null;
        for (int i = stack.length - 1; i >= 0; i--) {
            String className = stack[i].getClassName();
            boolean anonymous = false;
            for (String prefix : ANONYMOUS) {
                if (className.startsWith(prefix)) {
                    anonymous = true;
                    break;
                }
            }
            if (!anonymous) return stack[i].toString();
        }
        return null;
    }

    /**
     * Whether a thread of that name is still alive, without capturing any stacks.
     *
     * <p>Asked every few seconds, so it goes through {@code getThreadInfo} at depth zero rather
     * than {@code Thread.getAllStackTraces()}, which walks every stack in the process.
     */
    private static boolean running(String name) {
        try {
            ThreadMXBean threads = ManagementFactory.getThreadMXBean();
            for (ThreadInfo info : threads.getThreadInfo(threads.getAllThreadIds(), 0)) {
                if (info != null && name.equals(info.getThreadName())) return true;
            }
        } catch (RuntimeException e) {
            // Cannot tell, so assume it is still going: the effect is the original long wait,
            // which is the behaviour this shortcut is an optimisation of.
            return true;
        }
        return false;
    }

    /**
     * Says what is still running, and why that is a bug in something.
     *
     * <p>Non-daemon threads first, because one of those is the reason the JVM is still here, and the
     * server thread whether or not it is one - if the shutdown wedged rather than leaked, the server
     * thread's stack is the entire answer and it names the frame it is parked in.
     */
    private static void report(int seconds) {
        WorldPackMod.LOGGER.error("=======================================================");
        WorldPackMod.LOGGER.error("WorldPack stopped this server {} seconds ago for a pack switch, "
                + "and it has not exited.", seconds);
        WorldPackMod.LOGGER.error("Something is holding the JVM open. That is not WorldPack, but it "
                + "does break the restart, so WorldPack is ending the process now.");

        try {
            Set<Long> nonDaemon = nonDaemonIds();
            ThreadMXBean threads = ManagementFactory.getThreadMXBean();
            // Locks included: a shutdown that wedged is usually waiting on one, and which one is
            // most of the answer.
            ThreadInfo[] all = threads.dumpAllThreads(true, true);

            blame(all, nonDaemon);

            // Non-daemon first, because those are the ones that answer the question. The first
            // version of this printed in whatever order the JVM handed them over, and the culprit
            // came out twenty-second in a list of twenty-four indistinguishable stacks.
            for (boolean daemonPass : new boolean[] {false, true}) {
                for (ThreadInfo info : all) {
                    if (info == null) continue;
                    boolean daemon = !nonDaemon.contains(info.getThreadId());
                    if (daemon != daemonPass) continue;
                    Thread.State state = info.getThreadState();
                    boolean interesting = SERVER_THREAD.equals(info.getThreadName())
                            || state == Thread.State.BLOCKED
                            || state == Thread.State.WAITING
                            || state == Thread.State.TIMED_WAITING
                            || state == Thread.State.RUNNABLE;
                    if (!interesting) continue;

                    StringBuilder sb = new StringBuilder();
                    sb.append(daemon ? "[daemon]     " : "[NON-DAEMON] ");
                    sb.append('"').append(info.getThreadName()).append("\" ").append(state);
                    if (info.getLockName() != null) sb.append(" on ").append(info.getLockName());
                    for (StackTraceElement frame : info.getStackTrace()) {
                        sb.append("\n        at ").append(frame);
                    }
                    WorldPackMod.LOGGER.error(sb.toString());
                }
            }
        } catch (Throwable t) {
            // A diagnostic that throws must not stop the halt it was explaining.
            WorldPackMod.LOGGER.error("Could not dump threads: {}", t.toString());
        }

        WorldPackMod.LOGGER.error("=======================================================");
    }

    /**
     * Ids of every thread that is <b>not</b> a daemon.
     *
     * <p>{@link ThreadInfo} does not carry this, which is the one fact that decides the whole
     * question - a daemon thread cannot keep a JVM alive, so every daemon in the dump is noise.
     * Only live {@link Thread} objects know, so this is the one place that walks them.
     */
    // Thread.getId() rather than threadId(): this file is byte-identical in both trees and the
    // 1.20.1 one compiles against Java 17, where the replacement does not exist yet. The warning is
    // suppressed rather than the call changed, because changing it would break the other build.
    @SuppressWarnings("deprecation")
    private static Set<Long> nonDaemonIds() {
        Set<Long> out = new HashSet<>();
        try {
            for (Map.Entry<Thread, StackTraceElement[]> entry
                    : Thread.getAllStackTraces().entrySet()) {
                Thread thread = entry.getKey();
                if (thread != null && !thread.isDaemon()) out.add(thread.getId());
            }
        } catch (RuntimeException e) {
            // An empty set means everything prints as a daemon, which is wrong but harmless: the
            // stacks are all still there and the halt still happens.
            WorldPackMod.LOGGER.debug("Could not read daemon status: {}", e.toString());
        }
        return out;
    }

    /**
     * Names the threads that are actually the problem, before the stacks nobody reads.
     *
     * <p>A dump of twenty-four threads is not a diagnosis. Exactly one fact turns it into one -
     * which of them are non-daemon - and stating that in a sentence is the difference between a log
     * an operator can forward to a mod author and a wall of text they scroll past.
     *
     * <p>Default thread names get called out specifically. {@code pool-8-thread-1} and
     * {@code Thread-0} are what {@code Executors.defaultThreadFactory()} and a bare
     * {@code new Thread()} produce, and both are non-daemon by default - so a name in that shape is
     * both the likely culprit and a strong hint at the bug: somebody started a pool and never
     * named it, and never shut it down either.
     */
    private static void blame(ThreadInfo[] all, Set<Long> nonDaemon) {
        List<String> holding = new ArrayList<>();
        boolean serverThreadAlive = false;
        for (ThreadInfo info : all) {
            if (info == null) continue;
            if (SERVER_THREAD.equals(info.getThreadName())) serverThreadAlive = true;
            if (!nonDaemon.contains(info.getThreadId())) continue;
            if ("DestroyJavaVM".equals(info.getThreadName())) continue;
            holding.add(info.getThreadName());
        }

        if (serverThreadAlive) {
            WorldPackMod.LOGGER.error("The 'Server thread' is STILL RUNNING, so the shutdown itself "
                    + "wedged. Its stack below names the frame it is parked in - that is the mod to "
                    + "report this to.");
        } else {
            WorldPackMod.LOGGER.error("The 'Server thread' has finished, so the world saved and the "
                    + "shutdown completed. This is a leaked thread, not a broken save.");
        }

        if (holding.isEmpty()) {
            WorldPackMod.LOGGER.error("No non-daemon threads are left, which means the JVM should "
                    + "have exited on its own. Report this dump to WorldPack.");
            return;
        }

        WorldPackMod.LOGGER.error("{} non-daemon thread(s) are keeping this JVM alive: {}",
                holding.size(), String.join(", ", holding));

        // The whole point of having waited rather than dumped immediately.
        for (ThreadInfo info : all) {
            if (info == null || !nonDaemon.contains(info.getThreadId())) continue;
            String frame = SEEN_RUNNING.get(info.getThreadId());
            if (frame != null) {
                WorldPackMod.LOGGER.error("  '{}' was seen running {} while we waited. THAT is the "
                        + "mod to report this to.", info.getThreadName(), frame);
            }
        }
        for (String name : holding) {
            if (SEEN_RUNNING.containsKey(idOf(all, name))) continue;
            if (name.startsWith("pool-") || name.startsWith("Thread-")) {
                WorldPackMod.LOGGER.error("  '{}' has a default name, so whoever created it passed "
                        + "no thread factory - which is also why it is not a daemon. Its stack "
                        + "below usually names the library, if not the mod.", name);
            }
        }
        WorldPackMod.LOGGER.error("Please report this WITH the stacks below to whichever mod they "
                + "name.");
    }

    /** The id of the first thread with that name, or -1. Names are not unique; this is for lookup. */
    private static long idOf(ThreadInfo[] all, String name) {
        for (ThreadInfo info : all) {
            if (info != null && name.equals(info.getThreadName())) return info.getThreadId();
        }
        return -1L;
    }
}
