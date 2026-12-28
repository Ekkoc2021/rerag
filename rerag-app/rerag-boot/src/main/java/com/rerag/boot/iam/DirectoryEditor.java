package com.rerag.boot.iam;

import com.rerag.boot.iam.DirectoryPolicy.Department;
import com.rerag.boot.iam.DirectoryPolicy.Member;
import com.rerag.boot.iam.DirectoryPolicy.Role;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Short-lived draft owned by a single write transaction. Validate the entire graph before commit. */
final class DirectoryEditor {
    private static final Pattern CODE = Pattern.compile("[a-zA-Z0-9_-]{1,64}");
    private final DirectoryPolicy previous;
    private final Map<String, Member> users;
    private final Map<String, Department> departments;
    private final Map<String, Role> roles;
    private final Set<String> administrators;
    private final Set<String> spaces;

    DirectoryEditor(DirectoryPolicy previous, Set<String> administrators, Set<String> spaces) {
        this.previous = previous;
        this.administrators = administrators;
        this.spaces = spaces;
        users = new HashMap<>(previous.users());
        departments = new HashMap<>(previous.departments());
        roles = new HashMap<>(previous.roles());
    }

    void putUser(String id, String name, String department, Set<String> membership,
                 Set<String> directSpaces, boolean enabled) {
        require(!administrators.contains(id), HttpStatus.FORBIDDEN);
        var old = users.get(id);
        // Do not accept the credential origin or history boundary from an API caller.
        users.put(id, new Member(name, department, membership, directSpaces, enabled,
                old != null && old.bootstrap(), old == null ? Instant.EPOCH : old.historyAfter()));
    }

    void putRole(String id, Role role) {
        require(!DirectorySettings.BUILT_INS.containsKey(id), HttpStatus.FORBIDDEN);
        roles.put(id, role);
    }

    void putDepartment(String id, Department department) {
        require(!DirectoryPolicy.ROOT.equals(id), HttpStatus.FORBIDDEN);
        departments.put(id, department);
    }

    void deleteRole(String id) {
        require(!DirectorySettings.BUILT_INS.containsKey(id), HttpStatus.FORBIDDEN);
        require(roles.remove(id) != null, HttpStatus.NOT_FOUND);
    }

    void deleteDepartment(String id) {
        require(!DirectoryPolicy.ROOT.equals(id), HttpStatus.FORBIDDEN);
        require(departments.remove(id) != null, HttpStatus.NOT_FOUND);
    }

    DirectoryPolicy finish(Instant now) {
        require(users.size() <= 1000 && roles.size() <= 128 && departments.size() <= 256,
                HttpStatus.CONFLICT);
        roles.forEach((id, role) -> {
            validate(id, role.name());
            require(spaces.containsAll(role.spaces()), HttpStatus.BAD_REQUEST);
        });
        departments.forEach((id, department) -> {
            validate(id, department.name());
            require(roles.keySet().containsAll(department.roles()), HttpStatus.CONFLICT);
            validateParents(id);
        });
        var next = new DirectoryPolicy(users, departments, roles);
        users.forEach((id, member) -> {
            validate(id, member.name());
            require(spaces.containsAll(member.spaces()), HttpStatus.BAD_REQUEST);
            require(departments.containsKey(member.department())
                    && roles.keySet().containsAll(member.roles()), HttpStatus.CONFLICT);
            // Recompute descendants as well as directly edited users on role/department changes.
            if (previous.access(id).losesAccessTo(next.access(id))) {
                users.put(id, member.withCutoff(now));
            }
        });
        return new DirectoryPolicy(users, departments, roles);
    }

    private void validateParents(String id) {
        var visited = new HashSet<String>();
        while (!DirectoryPolicy.ROOT.equals(id)) {
            require(id != null && visited.add(id) && visited.size() <= 16, HttpStatus.BAD_REQUEST);
            var department = departments.get(id);
            require(department != null, HttpStatus.CONFLICT);
            id = department.parent();
        }
    }

    private static void validate(String id, String name) {
        require(CODE.matcher(id).matches() && name != null && !name.isBlank()
                && name.length() <= 80 && name.chars().noneMatch(Character::isISOControl),
                HttpStatus.BAD_REQUEST);
    }

    static void require(boolean valid, HttpStatus error) {
        if (!valid) throw new ResponseStatusException(error);
    }
}
