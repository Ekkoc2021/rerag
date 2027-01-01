package com.rerag.boot.iam;

import static com.rerag.boot.iam.Permission.*;

/** Only explicitly registered method/path pairs are reachable. Resource-level checks follow in services. */
public final class AccessRoutes {
    private AccessRoutes() {}

    public static boolean allowed(TenantDirectory.Session session, String method, String path) {
        var access = session.access();
        if (!access.active()) return false;
        if (path.equals("/actuator/prometheus")) return method.equals("GET") && access.has(OPERATE);
        if (!path.startsWith("/api/v1/")) return false;
        String route = method + " " + path.substring("/api/v1/".length());
        boolean sandbox = access.spaces().contains("sandbox");
        boolean canRead = access.has(READ) && !access.spaces().isEmpty();

        return switch (route) {
            case "GET iam/me", "GET auth/sessions", "GET auth/events", "POST auth/change" -> true;
            case "GET auth/keys", "POST auth/keys" -> canRead;
            case "POST telecom/search" -> canRead && access.spaces().contains("course");
            case "POST telecom/stats", "POST telecom/check", "POST telecom/compare" -> canRead && access.spaces().contains("course") && access.has(OPERATE);
            case "GET meeting/assets" -> canRead && access.spaces().contains("staff");
            case "GET meeting/orders/locations", "POST meeting/orders" ->
                    canRead && access.spaces().containsAll(java.util.Set.of("care", "retail"));
            case "GET meeting/orders", "POST meeting/orders/change" -> canRead &&
                    (access.spaces().contains("staff") || access.spaces().containsAll(java.util.Set.of("care", "retail")));
            case "POST meeting/assets", "POST meeting/assets/check", "POST meeting/orders/experience" -> canRead && access.has(OPERATE)
                    && access.has(PUBLISH) && access.spaces().contains("staff")
                    && access.publicationSpaces().contains("staff");
            case "GET meeting/journal/scope", "GET meeting/journal", "POST meeting/journal" -> canRead && access.spaces().stream()
                    .anyMatch(java.util.Set.of("retail", "care", "staff")::contains);
            case "GET iam/directory" -> session.administrator();
            case "GET iam/events" -> session.administrator() || access.has(AUDIT);
            case "GET lab/audit" -> access.has(AUDIT);
            case "GET quality", "POST quality/datasets", "POST quality/runs", "PUT quality/gates",
                 "GET quality/monitor", "PUT quality/monitor"
                    -> session.administrator() && canRead;
            case "GET agents" -> canRead;
            case "POST graph/search" -> canRead;
            case "POST graph/build", "POST graph/remove", "GET graph/documents" ->
                    canRead && access.has(PUBLISH);
            case "POST graph/preview" -> access.has(PUBLISH);
            case "GET governance/resources", "POST governance/resources", "POST governance/resources/probe" -> session.administrator();
            case "GET governance", "POST governance/models", "POST governance/prompts", "POST governance/agents",
                 "POST governance/probe", "POST governance/publish", "POST governance/withdraw" -> session.administrator();
            case "GET admin/activity" -> access.has(OPERATE);
            case "GET admin/submissions" -> sandbox && access.has(SUBMIT);
            case "GET admin/feedback", "GET improvement", "GET improvement/case",
                 "POST improvement/search", "POST improvement/labels", "POST improvement/versions", "GET improvement/export",
                 "POST improvement/rollout","GET improvement/ranker","POST improvement/ranker/train",
                 "POST improvement/ranker/rollout" -> session.administrator() && canRead;
            case "GET admin/conversations" -> canRead;
            case "POST answers/stream", "POST answers/cancel", "POST answers", "POST conversations", "POST lab/feedback", "GET lab/runs",
                 "POST lab/study", "POST lab/rank", "POST lab/experiment", "POST lab/diagnose" -> canRead;
            case "POST lab/submissions" -> sandbox && access.has(SUBMIT);
            case "GET lab/submissions" -> sandbox && access.has(REVIEW);
            case "GET answers/reconciliation", "POST answers/reconciliation" -> access.has(OPERATE);
            case "GET answers/receipts", "GET answers/metrics", "GET platform/status", "POST platform/vectors" -> access.has(OPERATE);
            case "GET platform/jobs", "POST platform/jobs" -> access.has(PUBLISH);
            default -> {
                if (route.matches("DELETE auth/(sessions|keys)/[a-f0-9-]{36}")) yield true;
                if (route.matches("POST auth/invite/[a-zA-Z0-9_-]{1,64}")) yield session.administrator();
                if (route.matches("POST meeting/trials/(A|B|C|D|VERIFIED|RANK_ONLY|RETRY|GLOBAL|ROUTED)")) {
                    yield canRead && access.spaces().stream().anyMatch(java.util.Set.of("retail","care","staff")::contains);
                }
                if (route.matches("GET quality/(datasets|runs)/[a-f0-9-]{36}")
                        || route.matches("POST quality/runs/[a-f0-9-]{36}/cancel")
                        || route.matches("PUT quality/runs/[a-f0-9-]{36}/reviews/[a-zA-Z0-9_-]+")) {
                    yield session.administrator() && canRead;
                }
                if (route.matches("PUT iam/(users|roles|departments)/[a-zA-Z0-9_-]+")
                        || route.matches("DELETE iam/(roles|departments)/[a-zA-Z0-9_-]+")
                        || route.matches("(POST|DELETE) iam/users/[a-zA-Z0-9_-]+/token")) {
                    yield session.administrator();
                }
                if (route.matches("PUT admin/feedback/[a-zA-Z0-9_-]+")) {
                    yield session.administrator() && canRead;
                }
                if (route.matches("GET admin/documents/[^/]+/versions")
                        || route.matches("GET (traces|documents)/[^/]+")
                        || route.matches("GET knowledge-bases/[^/]+/documents")
                        || route.matches("GET conversations/[^/]+/messages")
                        || route.matches("DELETE conversations/[^/]+")) yield canRead;
                if (route.matches("POST knowledge-bases/[^/]+/documents")) {
                    String space = route.split("/")[1];
                    yield access.has(PUBLISH) && access.publicationSpaces().contains(space);
                }
                if (route.matches("POST platform/jobs/[^/]+/retry")) yield access.has(PUBLISH);
                if (route.matches("DELETE documents/[^/]+")) {
                    yield access.has(PUBLISH) || (sandbox && access.has(REVIEW)
                            && route.startsWith("DELETE documents/sandbox-"));
                }
                yield sandbox && access.has(REVIEW) && (route.matches("GET lab/submissions/[^/]+")
                        || route.matches("POST lab/submissions/[^/]+/(approve|reject)"));
            }
        };
    }
}
