package com.rerag.boot.api;

import java.util.Properties;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LabAccessTest {
    @Test void publicPageDoesNotMakeDataPublic() throws Exception {
        var db=org.mockito.Mockito.mock(org.springframework.jdbc.core.JdbcTemplate.class);
        var filter=new LabAccess(user->java.util.Optional.empty(), db);
        for (String path : java.util.List.of("/","/index.html","/workspace.js","/workspace.css","/mark.svg","/lab.html","/console.html")) {
            var request=new org.springframework.mock.web.MockHttpServletRequest("GET",path);
            var response=new org.springframework.mock.web.MockHttpServletResponse();
            var chain=new org.springframework.mock.web.MockFilterChain();
            filter.doFilter(request,response,chain);
            assertSame(request,chain.getRequest());
        }
        assertFalse(LabAccess.allowed("learner","GET","/api/v1/platform/status"));
        assertFalse(LabAccess.allowed("learner","POST","/api/v1/platform/jobs"));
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
        assertFalse(LabAccess.allowed("editor","POST","/api/v1/lab/submissions/1/approve"));
        assertFalse(LabAccess.allowed("editor","POST","/api/v1/knowledge-bases/sandbox/documents"));
        assertTrue(LabAccess.allowed("approver","POST","/api/v1/lab/submissions/1/approve"));
        assertFalse(LabAccess.allowed("trainee","GET","/api/v1/lab/audit"));
        assertFalse(LabAccess.allowed("auditor","DELETE","/api/v1/documents/item"));
        assertTrue(LabAccess.allowed("approver","DELETE","/api/v1/documents/sandbox-item"));
        assertFalse(LabAccess.allowed("approver","DELETE","/api/v1/documents/item"));
    }
}
