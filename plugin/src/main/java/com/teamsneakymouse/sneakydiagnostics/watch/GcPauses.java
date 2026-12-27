package com.teamsneakymouse.sneakydiagnostics.watch;

import com.sun.management.GarbageCollectionNotificationInfo;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.util.ArrayList;
import java.util.List;
import javax.management.ListenerNotFoundException;
import javax.management.NotificationEmitter;
import javax.management.NotificationListener;
import javax.management.openmbean.CompositeData;

/** Garbage collection pauses as the JVM announces them; the callback runs on a JVM service thread. */
final class GcPauses implements AutoCloseable {
    record Pauses(int count, long millis, long maxMillis) {}

    private final List<NotificationEmitter> emitters = new ArrayList<>();
    private final NotificationListener listener = (notification, handback) -> {
        if (!notification.getType().equals(GarbageCollectionNotificationInfo.GARBAGE_COLLECTION_NOTIFICATION)) return;
        record(GarbageCollectionNotificationInfo.from((CompositeData) notification.getUserData()).getGcInfo().getDuration());
    };
    private final MemoryPoolMXBean oldGen;
    private int count;
    private long millis, max;

    GcPauses() {
        for (var collector : ManagementFactory.getGarbageCollectorMXBeans()) {
            // A "Cycles" bean (ZGC, Shenandoah) reports concurrent work, not a pause.
            if (collector.getName().contains("Cycles") || !(collector instanceof NotificationEmitter emitter)) continue;
            emitter.addNotificationListener(listener, null, null);
            emitters.add(emitter);
        }
        oldGen = ManagementFactory.getMemoryPoolMXBeans().stream().filter(pool -> pool.getName().contains("Old Gen")).findFirst().orElse(null);
    }

    private synchronized void record(long duration) {
        count++;
        millis += duration;
        max = Math.max(max, duration);
    }

    /** The pauses since the last call. */
    synchronized Pauses take() {
        var result = new Pauses(count, millis, max);
        count = 0;
        millis = max = 0;
        return result;
    }

    /** 0 when this collector has no old generation. */
    long oldGenBytes() { return oldGen == null ? 0 : oldGen.getUsage().getUsed(); }

    @Override public void close() {
        for (var emitter : emitters) {
            try { emitter.removeNotificationListener(listener); }
            catch (ListenerNotFoundException ignored) { }
        }
        emitters.clear();
    }
}
