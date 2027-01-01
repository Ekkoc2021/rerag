package com.rerag.boot.api;

import java.lang.management.ManagementFactory;

record JvmSample(long usedMiB, long maxMiB, int platformThreads, long gcMillis) {
    static JvmSample now() {
        var heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        long gc = ManagementFactory.getGarbageCollectorMXBeans().stream()
                .mapToLong(bean -> Math.max(0,bean.getCollectionTime())).sum();
        return new JvmSample(heap.getUsed() >> 20,heap.getMax() >> 20,
                ManagementFactory.getThreadMXBean().getThreadCount(),gc);
    }
}
