package com.rerag.boot.api;

import com.rerag.boot.iam.AccessRoutes;
import com.rerag.boot.iam.DirectoryPolicy;
import com.rerag.boot.iam.Permission;
import com.rerag.boot.iam.TenantDirectory;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LabAccessTest {
    static boolean allowed(Permission permission, String method, String path) {
        var access = new DirectoryPolicy.Access(true, Set.of(),
                Set.of(permission), Set.of("sandbox"), Set.of(), Instant.EPOCH);
        var session = new TenantDirectory.Session("primary", 1, "someone", false, false, access);
        return AccessRoutes.allowed(session, method, path);
    }
    @Test void publicPageDoesNotMakeDataPublic() throws Exception {
        var db=org.mockito.Mockito.mock(JdbcTemplate.class);
        var filter=new LabAccess(org.mockito.Mockito.mock(TenantDirectory.class), db);
        for (String path : List.of("/","/index.html","/workspace.js","/workspace.css","/mark.svg","/lab.html","/console.html","/iam.html","/iam.js","/iam.css")) {
            var request=new MockHttpServletRequest("GET",path);
            var response=new MockHttpServletResponse();
            var chain=new MockFilterChain();
            filter.doFilter(request,response,chain);
            assertSame(request,chain.getRequest());
        }
        assertFalse(allowed(Permission.READ,"GET","/api/v1/platform/status"));
        assertFalse(allowed(Permission.READ,"POST","/api/v1/platform/jobs"));
    }

    @Test void onlyBundledAdminAssetsArePublic() {
        assertTrue(LabAccess.adminAsset("/admin/index.html"));
        assertTrue(LabAccess.adminAsset("/admin/assets/index-A0_hB.js"));
        assertFalse(LabAccess.adminAsset("/admin/assets/index.js.map"));
        assertFalse(LabAccess.adminAsset("/admin/assets/../api/v1/iam/me"));
        assertFalse(LabAccess.adminAsset("/api/v1/admin/activity"));
    }

    @Test void tokenIsBoundToActor() {
        var users = new Properties();
        String token = "t".repeat(48);
        users.setProperty("editor",token);
        assertTrue(LabAccess.matches(users,"editor","Bearer "+token));
        assertFalse(LabAccess.matches(users,"approver","Bearer "+token));
        assertFalse(LabAccess.matches(users,"editor",null));
        assertFalse(LabAccess.matches(users,"editor","Bearer "+token+"a"));
    }

    @Test void authorCannotApproveOrWriteDirectly() {
        assertFalse(allowed(Permission.SUBMIT,"POST","/api/v1/lab/submissions/1/approve"));
        assertFalse(allowed(Permission.SUBMIT,"POST","/api/v1/knowledge-bases/sandbox/documents"));
        assertTrue(allowed(Permission.REVIEW,"POST","/api/v1/lab/submissions/1/approve"));
        assertFalse(allowed(Permission.READ,"GET","/api/v1/lab/audit"));
        assertFalse(allowed(Permission.AUDIT,"DELETE","/api/v1/documents/item"));
        assertTrue(allowed(Permission.REVIEW,"DELETE","/api/v1/documents/sandbox-item"));
        assertFalse(allowed(Permission.REVIEW,"DELETE","/api/v1/documents/item"));
    }
}
