package com.rerag.boot.api;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Kafka transports opaque wake-ups. Only PostgreSQL authorizes a document write.
 * Each Kafka client is owned by one independent task and is replaced on failure. */
@Component
@Profile("lab")
@ConditionalOnProperty(name="rerag.ingestion.kafka.bootstrap")
final class IngestionBridge {
    private final ScheduledExecutorService tasks = Executors.newScheduledThreadPool(2,
            Thread.ofPlatform().daemon().name("ingestion-bus-",0).factory());
    private final Properties connection = new Properties();
    private final String topic;
    private final String group;
    private final JdbcTemplate db;
    private final MeterRegistry meters;
    private final IngestionQueue queue;

    IngestionBridge(IngestionQueue queue, MeterRegistry meters, JdbcTemplate db,
                    @Value("${rerag.ingestion.kafka.bootstrap}") String brokers,
                    @Value("${rerag.ingestion.kafka.topic:rerag.ingestion.v1}") String topic,
                    @Value("${rerag.ingestion.kafka.client-file:}") String clientFile,
                    @Value("${rerag.deployment}") String deployment,
                    @Value("${rerag.role:combined}") String role) throws IOException {
        this.topic = topic;
        this.db = db;
        this.queue = queue;
        this.meters = meters;
        group = "rerag-" + deployment + "-ingestion-v1";
        if (brokers.isBlank()) return;
        db.execute("""
            create table if not exists ingestion_rejected (
                topic varchar(249), part int, position_id bigint,
                rejected_at timestamp with time zone default current_timestamp,
                primary key(topic,part,position_id))
            """);
        if (!clientFile.isBlank()) {
            try (var input = Files.newInputStream(Path.of(clientFile))) {
                connection.load(input);
            }
        }
        connection.put("bootstrap.servers", brokers);
        if (!role.equals("worker")) tasks.scheduleWithFixedDelay(this::publish, 1, 2, TimeUnit.SECONDS);
        if (!role.equals("api")) tasks.scheduleWithFixedDelay(this::consume, 1, 2, TimeUnit.SECONDS);
    }

    private void mark(String event) {
        meters.counter("rerag.ingestion.bus", "event",event).increment();
    }

    private void publish() {
        var props = new Properties();
        props.putAll(connection);
        props.put("acks", "all");
        props.put("enable.idempotence", "true");
        props.put("max.block.ms", "4000");
        props.put("request.timeout.ms", "4000");
        props.put("delivery.timeout.ms", "8000");
        try (var sender = new KafkaProducer<>(props, new StringSerializer(), new StringSerializer())) {
            while (!tasks.isShutdown()) {
                var ids = db.queryForList("""
                        with chosen as (
                          select id from ingestion_job where state='QUEUED' and attempts=0
                            and publish_after<=now() order by publish_after
                            for update skip locked limit 1)
                        update ingestion_job j set publish_after=now()+interval '15 seconds'
                        from chosen where j.id=chosen.id returning j.id
                        """, UUID.class);
                if (ids.isEmpty()) {
                    Thread.sleep(500);
                    continue;
                }
                UUID id = ids.getFirst();
                sender.send(new ProducerRecord<>(topic, id.toString(), id.toString())).get(10, TimeUnit.SECONDS);
                db.update("update ingestion_job set publish_after=null where id=? and attempts=0",id);
                mark("sent");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Exception failure) {
            if (!tasks.isShutdown()) mark("send_failed");
        }
    }

    private void consume() {
        var props = new Properties();
        props.putAll(connection);
        props.put("group.id", group);
        props.put("enable.auto.commit", "false");
        props.put("auto.offset.reset", "earliest");
        props.put("max.poll.records", "1");
        props.put("max.poll.interval.ms", "660000");
        props.put("allow.auto.create.topics", "false");
        try (var reader = new KafkaConsumer<>(props, new StringDeserializer(), new StringDeserializer())) {
            reader.subscribe(List.of(topic));
            while (!tasks.isShutdown()) {
                var records = reader.poll(Duration.ofMillis(500));
                if (records.isEmpty()) continue;
                for (var record : records) {
                    UUID id = parse(record.value());
                    if (id == null) {
                        db.update("""
                            insert into ingestion_rejected(topic,part,position_id) values (?,?,?)
                            on conflict do nothing
                            """,record.topic(),record.partition(),record.offset());
                        mark("invalid");
                    }
                    else mark(queue.claim(id) ? "claimed" : "ignored");
                }
                reader.commitSync(Duration.ofSeconds(5));
            }
        } catch (RuntimeException failure) {
            // Rejoin from the committed position. DB leases fence any redelivery.
            if (!tasks.isShutdown()) mark("receive_failed");
        }
    }

    static UUID parse(String raw) {
        if (raw == null || raw.length() != 36) return null;
        try {
            UUID id = UUID.fromString(raw);
            return id.toString().equals(raw) ? id : null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    @PreDestroy void close() { tasks.shutdownNow(); }
}
