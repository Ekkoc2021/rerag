package com.rerag.boot.iam;

import java.time.Instant;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** One immutable tenant snapshot. No bearer tokens or token digests are part of this model. */
public record DirectoryPolicy(Map<String, Member> users, Map<String, Department> departments,
                              Map<String, Role> roles) {
    public static final String ROOT = "root";

    public DirectoryPolicy {
        users = Map.copyOf(users);
        departments = Map.copyOf(departments);
        roles = Map.copyOf(roles);
    }

    public record Member(String name, String department, Set<String> roles, Set<String> spaces,
                         boolean enabled, boolean bootstrap, Instant historyAfter) {
        public Member {
            roles = Set.copyOf(roles);
            spaces = Set.copyOf(spaces);
        }

        Member withCutoff(Instant cutoff) {
            return new Member(name, department, roles, spaces, enabled, bootstrap, cutoff);
        }
    }

    public record Department(String name, String parent, Set<String> roles, boolean enabled) {
        public Department {
            roles = Set.copyOf(roles);
        }
    }

    public record Role(String name, Set<Permission> permissions, Set<String> spaces) {
        public Role {
            permissions = Set.copyOf(permissions);
            spaces = Set.copyOf(spaces);
        }
    }

    public record Access(boolean active, Set<String> roles, Set<Permission> permissions,
                         Set<String> spaces, Set<String> publicationSpaces, Instant historyAfter) {
        public Access {
            publicationSpaces = Set.copyOf(publicationSpaces);
            roles = Set.copyOf(roles);
            permissions = Set.copyOf(permissions);
            spaces = Set.copyOf(spaces);
        }

        public boolean has(Permission permission) {
            return active && permissions.contains(permission);
        }

        public Set<String> withdrawalSpaces(String documentId) {
            if (!has(Permission.REVIEW) || !spaces.contains("sandbox")
                    || documentId == null || !documentId.startsWith("sandbox-")) return publicationSpaces;
            var allowed = new HashSet<>(publicationSpaces);
            allowed.add("sandbox");
            return Set.copyOf(allowed);
        }

        boolean losesAccessTo(Access next) {
            return active && (!next.active || !next.spaces.containsAll(spaces)
                    || !next.permissions.containsAll(permissions));
        }
    }

    private static final Access DENIED = new Access(false, Set.of(), Set.of(), Set.of(), Set.of(), Instant.EPOCH);

    /** Inherit grants from ancestors. A disabled ancestor also blocks direct grants. */
    public Access access(String actor) {
        if (actor == null) return DENIED;
        Member user = users.get(actor);
        if (user == null || !user.enabled()) return DENIED;
        var membership = new HashSet<>(user.roles());
        var visited = new HashSet<String>();
        String current = user.department();
        while (current != null) {
            Department department = departments.get(current);
            if (department == null || !department.enabled() || !visited.add(current)) return DENIED;
            membership.addAll(department.roles());
            current = department.parent();
        }
        if (!visited.contains(ROOT)) return DENIED;

        var spaces = new HashSet<>(user.spaces());
        var permissions = new HashSet<Permission>();
        var publicationSpaces = new HashSet<String>();
        for (String id : membership) {
            Role role = roles.get(id);
            if (role == null) return DENIED;
            spaces.addAll(role.spaces());
            permissions.addAll(role.permissions());
            // Read grants from another role must never silently widen write permissions.
            if (role.permissions().contains(Permission.PUBLISH)) {
                publicationSpaces.addAll(role.spaces().isEmpty() ? user.spaces() : role.spaces());
            }
        }
        return new Access(true, membership, permissions, spaces, publicationSpaces, user.historyAfter());
    }
}
