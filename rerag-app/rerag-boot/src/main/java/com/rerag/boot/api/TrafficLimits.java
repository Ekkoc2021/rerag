package com.rerag.boot.api;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** Per-process ceilings. The cluster-wide provider budget is applied separately. */
@Component
@Profile("lab")
record TrafficLimits(@Value("${rerag.capacity.requests:6}") int requests,
                     @Value("${rerag.capacity.streams:24}") int streams,
                     @Value("${rerag.capacity.generations:6}") int generations) {
    TrafficLimits {
        if (requests < 1 || streams < 1 || generations < 1 || generations > streams)
            throw new IllegalArgumentException("Invalid rerag.capacity limits");
    }
}
