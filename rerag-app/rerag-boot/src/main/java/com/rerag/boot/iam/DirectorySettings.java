package com.rerag.boot.iam;

import com.rerag.boot.api.IdentityProperties;
import com.rerag.boot.iam.DirectoryPolicy.Department;
import com.rerag.boot.iam.DirectoryPolicy.Member;
import com.rerag.boot.iam.DirectoryPolicy.Role;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Bootstrap identities are imported once. Administrators and available spaces remain operator-owned. */
@ConfigurationProperties("rerag.iam")
public record DirectorySettings(Set<String> administrators, Map<String, Set<String>> assignments,
                                Map<String, Tenant> tenants) {
    public record Tenant(Set<String> users, Set<String> spaces) {}

    static final Map<String, Role> BUILT_INS = Map.of(
            "reader", role("知识问答", Permission.READ),
            "publisher", role("文档发布", Permission.PUBLISH),
            "author", role("沙箱投稿", Permission.SUBMIT),
            "reviewer", role("沙箱审批", Permission.REVIEW),
            "auditor", role("审计查询", Permission.AUDIT),
            "operator", role("平台运维", Permission.OPERATE));

    private static Role role(String name, Permission permission) {
        return new Role(name, Set.of(permission), Set.of());
    }

    DirectoryPolicy bootstrap(String tenant, IdentityProperties initial) {
        Tenant configuration = tenants.get(tenant);
        if (configuration == null || administrators.isEmpty()
                || !configuration.users().containsAll(administrators)) {
            throw new IllegalStateException("Missing tenant or bootstrap administrator");
        }
        var users = new HashMap<String, Member>();
        for (String id : configuration.users()) {
            var grants = initial.users().get(id);
            if (grants == null) throw new IllegalStateException("Missing bootstrap user");
            // A shared lab configuration may list more spaces than this deployment permits.
            var spaces = grants.stream().filter(configuration.spaces()::contains)
                    .collect(java.util.stream.Collectors.toSet());
            users.put(id, new Member(id, DirectoryPolicy.ROOT,
                    assignments.getOrDefault(id, Set.of("reader")), spaces, true, true, Instant.EPOCH));
        }
        var root = new Department("组织根节点", null, Set.of(), true);
        var seed = new DirectoryPolicy(users, Map.of(DirectoryPolicy.ROOT, root), BUILT_INS);
        return new DirectoryEditor(seed, administrators, configuration.spaces()).finish(Instant.EPOCH);
    }
}
