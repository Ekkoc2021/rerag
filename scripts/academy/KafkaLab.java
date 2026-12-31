import java.time.Duration;
import java.util.Set;
import org.apache.kafka.clients.consumer.*;
import org.apache.kafka.common.TopicPartition;

// No broker or network. Reinstall the retained record after seek to simulate a fresh fetch.
public class KafkaLab {
    private static final TopicPartition P0 = new TopicPartition("training", 0);
    private static final Set<TopicPartition> PARTITIONS = Set.of(P0);

    public static void main(String[] args) {
        try (var reader = new MockConsumer<String, String>(OffsetResetStrategy.EARLIEST)) {
            reader.assign(PARTITIONS);
            reader.seek(P0, 0);
            reader.commitSync(); // explicit starting checkpoint for this lesson
            check(reader, "start", 0, 0);
            var done = new java.util.HashSet<String>();
            String job = poll(reader);
            if (!done.add(job)) throw new AssertionError("first claim failed");
            check(reader, "DONE before commit", 1, 0);

            // Simulate restoring the group's saved position, not a real restart/rebalance.
            reader.seek(P0, committed(reader));
            check(reader, "restore", 0, 0);
            if (done.add(poll(reader))) throw new AssertionError("replayed side effect");
            check(reader, "replayed, ignored", 1, 0);
            reader.commitSync();
            check(reader, "commitSync", 1, 1);
            System.out.println("PASS deliveries=2 business_writes=" + done.size());
        }
    }

    private static String poll(MockConsumer<String, String> reader) {
        reader.addRecord(new ConsumerRecord<>(P0.topic(), P0.partition(), 0, "A", "A"));
        var batch = reader.poll(Duration.ZERO);
        if (batch.count() != 1) throw new AssertionError("expected one record");
        return batch.iterator().next().value();
    }

    private static long committed(MockConsumer<String, String> reader) {
        return reader.committed(PARTITIONS).get(P0).offset();
    }

    private static void check(MockConsumer<String, String> reader, String step, long position, long saved) {
        long actual = reader.position(P0);
        long checkpoint = committed(reader);
        System.out.printf("%-20s position=%d committed=%d%n", step, actual, checkpoint);
        if (actual != position || checkpoint != saved) throw new AssertionError(step);
    }
}
