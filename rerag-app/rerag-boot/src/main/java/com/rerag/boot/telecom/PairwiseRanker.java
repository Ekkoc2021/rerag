package com.rerag.boot.telecom;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Set;
import static com.rerag.boot.telecom.OperatorIndex.*;

/** Offline model artifact. The caller cannot provide weights, versions or training labels. */
record PairwiseRanker(String model, String version, String handbook, double[] random, double[] hard) {
    void validate(byte[] data) {
        try {
            var checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
            if (!checksum.equals(handbook) || !"pairwise-v1".equals(version) ||
                    hard.length != random.length || hard.length <= 5 || model.isBlank()) {
                throw new IllegalArgumentException("Incompatible ranking release");
            }
            for (var weights : new double[][]{random, hard}) {
                for (double weight : weights) {
                    if (!Double.isFinite(weight) || Math.abs(weight) > 100)
                        throw new IllegalArgumentException("Invalid ranking weight");
                }
            }
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    double score(Method method, Set<String> terms, double[] q, Row row) {
        var weights = method == Method.HARD ? hard : random;
        if (q.length + 5 != weights.length || q.length != row.late().length)
            throw new TelecomEncoder.Unavailable();
        double score = weights[0] * dot(q, row.raw()) + weights[1] * dot(q, row.enhanced())
                + weights[2] * coverage(terms, row.page().title()) + weights[3] * coverage(terms, row.text())
                + weights[4] * coverage(terms, row.context());
        // A low-cost diagonal transformation of the query, learned jointly with the five features.
        for (int j = 0; j < q.length; j++) score += weights[j + 5] * 8 * q[j] * row.late()[j];
        return score;
    }
}
