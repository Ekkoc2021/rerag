package com.rerag.boot.iam;

import com.rerag.boot.iam.DirectoryPolicy.Department;
import com.rerag.boot.iam.DirectoryPolicy.Role;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;

/** Directory mutations replace one resource and always require the revision observed by the editor. */
@RestController
@Profile("lab")
@RequestMapping("/api/v1/iam")
public class DirectoryController {
    private final TenantDirectory directory;

    public DirectoryController(TenantDirectory directory) {
        this.directory = directory;
    }

    public record UserInput(@Positive long revision, @NotBlank String name, @NotBlank String department,
                            @NotNull @Size(max = 128) Set<@NotBlank String> roles,
                            @NotNull Set<@NotBlank String> spaces, @NotNull Boolean enabled) {}

    public record DepartmentInput(@Positive long revision, @NotBlank String name, @NotBlank String parent,
                                  @NotNull @Size(max = 128) Set<@NotBlank String> roles,
                                  @NotNull Boolean enabled) {}

    public record RoleInput(@Positive long revision, @NotBlank String name,
                            @NotNull Set<@NotNull Permission> permissions,
                            @NotNull Set<@NotBlank String> spaces) {}

    public record Revision(long revision) {}

    @GetMapping("/me")
    public TenantDirectory.Session me(@RequestHeader("X-User-Id") String actor) {
        return directory.current(actor);
    }

    @GetMapping("/directory")
    public TenantDirectory.DirectoryView list() {
        return directory.directory();
    }

    @GetMapping("/events")
    public List<Map<String, Object>> events() {
        return directory.events();
    }

    @PutMapping("/users/{id}")
    public Revision user(@RequestHeader("X-User-Id") String actor, @PathVariable String id,
                         @Valid @RequestBody UserInput input) {
        return new Revision(directory.edit(actor, input.revision(), "PUT_USER", id, editor ->
                editor.putUser(id, input.name(), input.department(), input.roles(), input.spaces(), input.enabled())));
    }

    @PutMapping("/departments/{id}")
    public Revision department(@RequestHeader("X-User-Id") String actor, @PathVariable String id,
                               @Valid @RequestBody DepartmentInput input) {
        return new Revision(directory.edit(actor, input.revision(), "PUT_DEPARTMENT", id, editor ->
                editor.putDepartment(id, new Department(input.name(), input.parent(), input.roles(), input.enabled()))));
    }

    @PutMapping("/roles/{id}")
    public Revision role(@RequestHeader("X-User-Id") String actor, @PathVariable String id,
                         @Valid @RequestBody RoleInput input) {
        return new Revision(directory.edit(actor, input.revision(), "PUT_ROLE", id, editor ->
                editor.putRole(id, new Role(input.name(), input.permissions(), input.spaces()))));
    }

    @DeleteMapping("/departments/{id}")
    public Revision deleteDepartment(@RequestHeader("X-User-Id") String actor, @PathVariable String id,
                                     @RequestParam long revision) {
        return new Revision(directory.edit(actor, revision, "DELETE_DEPARTMENT", id,
                editor -> editor.deleteDepartment(id)));
    }

    @DeleteMapping("/roles/{id}")
    public Revision deleteRole(@RequestHeader("X-User-Id") String actor, @PathVariable String id,
                               @RequestParam long revision) {
        return new Revision(directory.edit(actor, revision, "DELETE_ROLE", id, editor -> editor.deleteRole(id)));
    }

    @PostMapping("/users/{id}/token")
    public TenantDirectory.IssuedToken issue(@RequestHeader("X-User-Id") String actor, @PathVariable String id,
                                             @RequestParam long revision) {
        return directory.issue(actor, revision, id);
    }

    @DeleteMapping("/users/{id}/token")
    public Revision revoke(@RequestHeader("X-User-Id") String actor, @PathVariable String id,
                           @RequestParam long revision) {
        return new Revision(directory.revoke(actor, revision, id));
    }
}
