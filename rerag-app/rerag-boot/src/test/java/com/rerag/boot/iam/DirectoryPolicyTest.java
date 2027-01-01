package com.rerag.boot.iam;

import static org.junit.jupiter.api.Assertions.*;

import com.rerag.boot.api.IdentityProperties;
import com.rerag.boot.iam.DirectoryPolicy.Department;
import com.rerag.boot.iam.DirectoryPolicy.Role;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

class DirectoryPolicyTest {
    private static final Instant NOW = Instant.parse("2026-04-15T00:30:10.019Z");
    private static final Set<String> ADMINS = Set.of("owner");
    private static final Set<String> SPACES = Set.of("course", "sandbox");

    private DirectoryPolicy seed() {
        var tenant = new DirectorySettings.Tenant(Set.of("owner", "sam"), SPACES);
        var settings = new DirectorySettings(ADMINS, Map.of(), Map.of("blue", tenant));
        return settings.bootstrap("blue", new IdentityProperties(Map.of("owner", Set.of("course"),
                "sam", Set.of("course", "staff"), "another", Set.of("course"))));
    }

    private DirectoryEditor edit(DirectoryPolicy policy) {
        return new DirectoryEditor(policy, ADMINS, SPACES);
    }

    private DirectoryPolicy example() {
        var editor = edit(seed());
        editor.putRole("lesson", new Role("课程", Set.of(Permission.READ), Set.of("course")));
        editor.putDepartment("training", new Department("培训部", "root", Set.of("lesson"), true));
        editor.putDepartment("east", new Department("东区", "training", Set.of(), true));
        editor.putUser("lee", "李", "east", Set.of("author"), Set.of("sandbox"), true);
        return editor.finish(NOW);
    }

    @Test void bootstrapIsTenantScopedAndRoundTripsThroughJson() {
        var policy = seed();
        assertFalse(policy.access("another").active());
        assertFalse(policy.access(null).active());
        assertEquals(Set.of("course"), policy.access("sam").spaces());
        var json = JsonMapper.builder().build();
        assertEquals(example(), json.readValue(json.writeValueAsString(example()), DirectoryPolicy.class));
    }

    @Test void ancestorAndDirectGrantsAreCombined() {
        var access = example().access("lee");
        assertEquals(SPACES, access.spaces());
        assertEquals(Set.of(Permission.READ, Permission.SUBMIT), access.permissions());
        assertThrows(UnsupportedOperationException.class, () -> access.spaces().add("staff"));
    }

    @Test void disablingParentBlocksDirectGrantsAndReactivationCannotRestoreHistory() {
        var policy = example();
        var draft = edit(policy);
        draft.putDepartment("training", new Department("培训部", "root", Set.of("lesson"), false));
        var disabled = draft.finish(NOW);
        assertFalse(disabled.access("lee").active());
        var restore = edit(disabled);
        restore.putDepartment("training", policy.departments().get("training"));
        assertEquals(NOW, restore.finish(NOW.plusSeconds(1)).access("lee").historyAfter());
    }

    @Test void shrinkingAnInheritedRoleInvalidatesOnlyAffectedUsers() {
        var draft = edit(example());
        draft.putRole("lesson", new Role("课程", Set.of(Permission.READ), Set.of()));
        var policy = draft.finish(NOW);
        assertEquals(Set.of("sandbox"), policy.access("lee").spaces());
        assertEquals(NOW, policy.access("lee").historyAfter());
        assertEquals(Instant.EPOCH, policy.access("sam").historyAfter());
    }

    @Test void addingPermissionsPreservesHistoryAndBootstrapOrigin() {
        var draft = edit(example());
        draft.putUser("sam", "Sam", "east", Set.of("reader"), SPACES, true);
        var sam = draft.finish(NOW).users().get("sam");
        assertTrue(sam.bootstrap());
        assertEquals(Instant.EPOCH, sam.historyAfter());
    }

    @Test void cycleAndDanglingReferencesAreRejected() {
        var cycle = edit(example());
        cycle.putDepartment("training", new Department("循环", "east", Set.of(), true));
        assertThrows(ResponseStatusException.class, () -> cycle.finish(NOW));
        var orphan = edit(example());
        orphan.deleteRole("lesson");
        assertThrows(ResponseStatusException.class, () -> orphan.finish(NOW));
        var missing = edit(example());
        missing.deleteDepartment("east");
        assertThrows(ResponseStatusException.class, () -> missing.finish(NOW));
    }

    @Test void administratorAndRootAndBuiltInsAreProtected() {
        var draft = edit(example());
        assertThrows(ResponseStatusException.class, () ->
                draft.putUser("owner", "Owner", "east", Set.of(), Set.of(), false));
        assertThrows(ResponseStatusException.class, () -> draft.deleteDepartment("root"));
        assertThrows(ResponseStatusException.class, () -> draft.deleteRole("reader"));
        assertThrows(ResponseStatusException.class, () ->
                draft.putRole("reader", new Role("外部", Set.of(Permission.OPERATE), SPACES)));
    }

    @Test void spacesOutsideTheDeploymentCannotBeAssigned() {
        var draft = edit(example());
        draft.putRole("foreign", new Role("外部", Set.of(), Set.of("staff")));
        assertThrows(ResponseStatusException.class, () -> draft.finish(NOW));
    }

    @Test void noImplicitReadOrAdministrationAndNoFallbackForUnknownRoutes() {
        var access = example().access("lee");
        var session = new TenantDirectory.Session("blue", 1, "lee", false, false, access);
        assertFalse(AccessRoutes.allowed(session, "GET", "/api/v1/iam/directory"));
        assertFalse(AccessRoutes.allowed(session, "GET", "/api/v1/new-feature"));
        assertTrue(AccessRoutes.allowed(session, "POST", "/api/v1/lab/submissions"));
        assertFalse(AccessRoutes.allowed(session, "POST", "/api/v1/lab/submissions/1/approve"));
        var empty = new DirectoryPolicy.Access(true, Set.of(), Set.of(Permission.READ), Set.of(), Set.of(), NOW);
        var unassigned = new TenantDirectory.Session("blue", 2, "unassigned", false, false, empty);
        assertTrue(AccessRoutes.allowed(unassigned, "GET", "/api/v1/iam/me"));
        assertFalse(AccessRoutes.allowed(unassigned, "POST", "/api/v1/answers"));
    }

    @Test void readOnlySpaceDoesNotBecomeWritableViaAnotherRole() {
        var draft = edit(example());
        draft.putRole("publishLab", new Role("沙箱发布", Set.of(Permission.PUBLISH), Set.of("sandbox")));
        draft.putUser("lee", "李", "east", Set.of("publishLab"), Set.of(), true);
        var access = draft.finish(NOW).access("lee");
        assertEquals(SPACES, access.spaces());
        assertEquals(Set.of("sandbox"), access.publicationSpaces());
        var session = new TenantDirectory.Session("blue", 1, "lee", false, false, access);
        assertFalse(AccessRoutes.allowed(session, "POST", "/api/v1/knowledge-bases/course/documents"));
        assertTrue(AccessRoutes.allowed(session, "POST", "/api/v1/knowledge-bases/sandbox/documents"));
    }

    @Test void reviewerCanWithdrawOnlySandboxDocumentsEvenWithAdditionalReadAccess() {
        var draft = edit(example());
        draft.putUser("lee", "李", "east", Set.of("reviewer"), Set.of("sandbox"), true);
        var access = draft.finish(NOW).access("lee");
        assertEquals(SPACES, access.spaces());
        assertEquals(Set.of("sandbox"), access.withdrawalSpaces("sandbox-guide"));
        assertEquals(Set.of(), access.withdrawalSpaces("guide"));
    }

    @Test void adminRoutesRequireBusinessRightsEvenWhenTheUrlIsKnown() {
        var reader = new TenantDirectory.Session("blue", 1, "sam", false, true, example().access("sam"));
        var owner = new TenantDirectory.Session("blue", 1, "owner", true, true, example().access("owner"));
        var editor = new TenantDirectory.Session("blue", 1, "lee", false, false, example().access("lee"));
        String run = "/api/v1/quality/runs/095de521-b3a2-4615-b939-901ceb6ba3fe";
        String resources = "/api/v1/governance/resources";
        assertFalse(AccessRoutes.allowed(reader,"GET",resources));
        assertFalse(AccessRoutes.allowed(editor,"POST",resources));
        assertFalse(AccessRoutes.allowed(reader,"POST",resources+"/probe"));
        assertTrue(AccessRoutes.allowed(owner,"GET",resources));
        assertTrue(AccessRoutes.allowed(owner,"POST",resources));
        assertTrue(AccessRoutes.allowed(owner,"POST",resources+"/probe"));
        assertFalse(AccessRoutes.allowed(reader,"GET",run));
        assertFalse(AccessRoutes.allowed(reader,"PUT","/api/v1/quality/gates"));
        assertFalse(AccessRoutes.allowed(reader,"PUT","/api/v1/quality/monitor"));
        assertFalse(AccessRoutes.allowed(reader,"GET","/api/v1/quality/monitor"));
        assertTrue(AccessRoutes.allowed(owner,"GET",run));
        assertTrue(AccessRoutes.allowed(owner,"PUT",run + "/reviews/Q1"));
        assertFalse(AccessRoutes.allowed(owner,"DELETE",run));
        assertTrue(AccessRoutes.allowed(reader, "GET", "/api/v1/agents"));
        assertFalse(AccessRoutes.allowed(reader, "GET", "/api/v1/governance"));
        assertTrue(AccessRoutes.allowed(owner, "GET", "/api/v1/governance"));
        for (String operation : new String[]{"models", "prompts", "agents", "probe", "publish", "withdraw"}) {
            assertFalse(AccessRoutes.allowed(reader, "POST", "/api/v1/governance/" + operation));
            assertTrue(AccessRoutes.allowed(owner, "POST", "/api/v1/governance/" + operation));
        }
        assertTrue(AccessRoutes.allowed(reader, "GET", "/api/v1/admin/conversations"));
        assertTrue(AccessRoutes.allowed(reader, "GET", "/api/v1/admin/documents/guide/versions"));
        assertFalse(AccessRoutes.allowed(reader, "GET", "/api/v1/admin/submissions"));
        assertTrue(AccessRoutes.allowed(editor, "GET", "/api/v1/admin/submissions"));
        assertFalse(AccessRoutes.allowed(reader, "GET", "/api/v1/admin/feedback"));
        assertFalse(AccessRoutes.allowed(reader, "PUT", "/api/v1/admin/feedback/trace1"));
        assertTrue(AccessRoutes.allowed(owner, "GET", "/api/v1/admin/feedback"));
        assertTrue(AccessRoutes.allowed(owner, "PUT", "/api/v1/admin/feedback/trace1"));
        assertFalse(AccessRoutes.allowed(owner, "GET", "/api/v1/admin/activity"));
        assertFalse(AccessRoutes.allowed(owner, "POST", "/api/v1/admin/feedback/trace1"));
    }

    @Test void localTokenIsRandomAndOnlyItsBearerFormMatches() {
        String token = LocalTokens.generate();
        byte[] digest = LocalTokens.digest(token);
        assertTrue(LocalTokens.matches(digest, "Bearer " + token));
        assertFalse(LocalTokens.matches(digest, token));
        assertFalse(LocalTokens.matches(digest, "Bearer " + LocalTokens.generate()));
        assertFalse(new TenantDirectory.IssuedToken(2, token, NOW).toString().contains(token));
    }
}
