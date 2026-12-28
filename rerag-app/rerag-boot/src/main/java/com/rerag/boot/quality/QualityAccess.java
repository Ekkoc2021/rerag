package com.rerag.boot.quality;

import com.rerag.boot.iam.Permission;
import com.rerag.boot.iam.TenantDirectory;
import com.rerag.boot.quality.Quality.Dataset;
import com.rerag.boot.quality.Quality.Run;
import java.time.Instant;
import java.util.Set;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
@Profile("lab")
final class QualityAccess {
    private final TenantDirectory directory;

    QualityAccess(TenantDirectory directory) { this.directory = directory; }

    record Scope(Set<String> spaces, Instant historyAfter) {
        boolean sees(Dataset data) {
            return data.created().isAfter(historyAfter) && spaces.containsAll(data.spaces());
        }

        void require(Dataset data) {
            QualityStore.require(sees(data), HttpStatus.NOT_FOUND);
        }

        void require(Run run, Dataset data) {
            require(data);
            QualityStore.require(run.created().isAfter(historyAfter), HttpStatus.NOT_FOUND);
        }
    }

    Scope scope(String actor) {
        var session = directory.session(actor);
        var access = session.access();
        QualityStore.require(session.administrator() && access.has(Permission.READ)
                && !access.spaces().isEmpty(), HttpStatus.FORBIDDEN);
        return new Scope(access.spaces(), access.historyAfter());
    }
}
