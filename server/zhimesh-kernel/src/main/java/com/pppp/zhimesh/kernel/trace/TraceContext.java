package com.pppp.zhimesh.kernel.trace;

import org.slf4j.MDC;

import java.util.Map;
import java.util.TreeMap;

public final class TraceContext implements AutoCloseable {

    public static final String HEADER = "X-Trace-Id";
    private static final String KEY = "traceId";
    private final String previous = current();

    private TraceContext(String traceId) {
        set(traceId);
    }

    public static TraceContext open(String traceId) {
        return new TraceContext(traceId);
    }

    public static String current() {
        return MDC.get(KEY);
    }

    public static Runnable capture(Runnable task) {
        String traceId = current();
        return () -> {
            try (var scope = open(traceId)) {
                task.run();
            }
        };
    }

    public static Map<String, String> headers(Map<String, String> configured) {
        var result = new TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER);
        if (configured != null) {
            result.putAll(configured);
        }
        result.remove(HEADER);
        if (current() != null) {
            result.put(HEADER, current());
        }
        return result;
    }

    private static void set(String traceId) {
        if (traceId == null) {
            MDC.remove(KEY);
        } else {
            MDC.put(KEY, traceId);
        }
    }

    @Override
    public void close() {
        set(previous);
    }
}
