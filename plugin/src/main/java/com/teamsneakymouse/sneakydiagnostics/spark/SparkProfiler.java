package com.teamsneakymouse.sneakydiagnostics.spark;

import java.util.Map;

/** Keeps spark's optional, version-sensitive implementation outside capture coordination. */
public interface SparkProfiler {
    Session open(String captureId) throws Exception;

    /** True while somebody's own profile runs, which {@link #open} would cancel. spark's background profiler is not one. */
    default boolean inUse() { return false; }

    interface Session {
        boolean owned();
        boolean current() throws Exception;
        Map<String, Object> details() throws Exception;
        void stop() throws Exception;
        byte[] export() throws Exception;
    }
}
