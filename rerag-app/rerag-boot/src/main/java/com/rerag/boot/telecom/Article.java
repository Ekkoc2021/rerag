package com.rerag.boot.telecom;

import com.rerag.service.retrieval.EvidenceHit;
import com.rerag.service.retrieval.TrustLevel;
import java.util.Optional;
import java.util.regex.Pattern;

/** Optional portable record format for reviewed text. Never parse an answer or user input as evidence. */
public record Article(String subject, String field, String value, EvidenceHit source) {
    private static final Pattern FORMAT = Pattern.compile(
            "(?:^|\\R)【([^【】\\r\\n]{2,60})】([^：:【】\\r\\n]{1,28})[：:]([^【】\\r\\n]{1,240})\\s*$");

    public static Optional<Article> from(EvidenceHit hit) {
        if (hit.trust()!=TrustLevel.OFFICIAL) return Optional.empty();
        var match = FORMAT.matcher(hit.text().strip());
        if (!match.find()) return Optional.empty();
        String prefix = hit.text().strip().substring(0,match.start()).strip();
        if (!prefix.isEmpty() && !prefix.matches("(?m)(?:#{1,6} [^\\r\\n]+\\s*)+"))
            return Optional.empty();
        return Optional.of(new Article(match.group(1).strip(), match.group(2).strip(),
                match.group(3).strip(),hit));
    }

    public String key() { return subject + " / " + field; }
}
