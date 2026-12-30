import java.util.List;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;

/** Run the five external-service suites on the pilot machine, with no credentials on the workstation. */
public final class Integration39 {
    public static void main(String[] args) {
        var tests = List.of("persistence.JdbcConversationStorePostgresTest",
                "persistence.JdbcDocumentCatalogPostgresTest",
                "persistence.JdbcDocumentVersionStorePostgresTest",
                "persistence.JdbcTraceStorePostgresTest",
                "retrieval.es.ElasticsearchEvidenceIndexContractTest");
        var launcher = LauncherFactory.create();
        var counts = new SummaryGeneratingListener();
        var request = LauncherDiscoveryRequestBuilder.request()
                .selectors(tests.stream().map(name -> DiscoverySelectors.selectClass("com.rerag.service." + name)).toList())
                .build();
        launcher.execute(request, counts);
        var result = counts.getSummary();
        System.out.printf("IT39 discovered=%d successful=%d failed=%d aborted=%d skipped=%d%n",
                result.getTestsFoundCount(), result.getTestsSucceededCount(), result.getTestsFailedCount(),
                result.getTestsAbortedCount(), result.getTestsSkippedCount());
        for (var failure : result.getFailures()) {
            System.out.println("IT39 failure=" + failure.getException().getClass().getSimpleName());
        }
        if (result.getTestsSucceededCount() != 74 || result.getTotalFailureCount() != 0) System.exit(1);
    }
}
