package com.rerag.boot.api;

import java.util.*;
import java.util.function.LongSupplier;

/** Bounded process-local sample. Record only scalar values and provisioned resource IDs. */
final class ModelWindow {
    static final int SIZE = 2048;
    record Sample(String id, long when, long elapsed, boolean ok, Integer input, Integer output) {}
    record Report(int calls, long errors, long missing, long input, long output, long p50, long p95, long p99) {}
    private final ArrayDeque<Sample> rows = new ArrayDeque<>();
    private final LongSupplier clock;
    ModelWindow(LongSupplier clock) { this.clock = clock; }

    synchronized void record(String id, long ms, boolean ok, Integer input, Integer output) {
        if (rows.size() == SIZE) rows.removeFirst();
        rows.addLast(new Sample(id,clock.getAsLong(),ms,ok,input,output));
    }

    Map<String,Report> reports() {
        List<Sample> copy;
        synchronized (this) { copy = List.copyOf(rows); }
        long cutoff = clock.getAsLong() - 900000;
        var groups = new HashMap<String,List<Sample>>();
        for (var s : copy) if (s.when >= cutoff)
            groups.computeIfAbsent(s.id,ignored -> new ArrayList<>()).add(s);
        var result = new HashMap<String,Report>();
        groups.forEach((id,values) -> {
            long errors=0, missing=0, input=0, output=0;
            int i=0;
            var latencies = new long[values.size()];
            for (var s : values) {
                if (!s.ok) errors++;
                if (s.input == null || s.input <= 0 || s.output == null || s.output <= 0) missing++;
                else {
                    input += s.input;
                    output += s.output;
                }
                latencies[i++] = s.elapsed;
            }
            Arrays.sort(latencies);
            result.put(id,new Report(values.size(),errors,missing,input,output,
                    percentile(latencies,50),percentile(latencies,95),percentile(latencies,99)));
        });
        return result;
    }

    private static long percentile(long[] sorted, int pct) {
        return sorted[(sorted.length*pct+99)/100-1];
    }
}
