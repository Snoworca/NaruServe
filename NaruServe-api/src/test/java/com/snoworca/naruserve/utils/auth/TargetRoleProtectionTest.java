package com.snoworca.naruserve.utils.auth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientRequest;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse;
import com.snoworca.naruserve.utils.auth.audit.AuditEvent;
import com.snoworca.naruserve.utils.auth.user.AuthUser;
import org.junit.After;
import org.junit.Test;

/** Target protection compares the roles of the target, not only its scopes (SEC-IAM-011). */
public class TargetRoleProtectionTest {

    private static final String USERS = "/auth/admin/users/";
    private static final String KEYS = "/auth/admin/apikeys";
    private static final String GROUPS = "/auth/admin/groups/";
    /** Every PATCH body that needs target protection. */
    private static final String[] PATCHES = {"{\"password\":\"a-long-password-1\"}", "{\"username\":\"renamed\"}",
        "{\"attributes\":{\"email\":\"x@example.com\"}}", "{\"enabled\":false}", "{\"roles\":[]}"};

    private final AdminFixture f = new AdminFixture();
    private final AdminFixture.ListKeys keys = new AdminFixture.ListKeys();
    private int desks;

    @After
    public void stop() {
        f.stop();
    }

    /** The shared policy with {@code owner}, a declared role that confers no scope; {@code owners} confers it. */
    private void start() {
        f.start(b -> b.roles(AdminFixture.policy().role("owner").build()).apiKeys(keys)
                .allowAdminScopesOnApiKeys(true).lockout(Lockout.after(5).forMinutes(15)));
        f.groups.confer("owners", "owner").confer("team");
    }

    private String desk(String... more) throws Exception {
        String[] roles = new String[more.length + 3];
        System.arraycopy(new String[] {"usersall", "groupswriter", "keyswriter"}, 0, roles, 0, 3);
        System.arraycopy(more, 0, roles, 3, more.length);
        return f.user("desk" + desks++, roles);
    }

    private long denied() {
        long n = 0;
        for (AuditEvent e : f.audit) {
            n += e.getType().equals(AuditEvent.GRANT_DENIED) ? 1 : 0;
        }
        return n;
    }

    private void assertRefused(String what, String actor, String method, String path, String body) throws Exception {
        long before = denied();
        ClientResponse r = f.call(method, path, actor, body);
        assertEquals(what + ": " + r.text(), 403, r.status());
        assertEquals(what, "insufficient_scope", AuthTestSupport.code(r));
        assertEquals(what + ": one event", before + 1, denied());
    }

    private static String issue(String owner, String password) {
        return "{\"ownerUserId\":\"" + owner + "\",\"name\":\"ci\",\"scopes\":[],\"password\":\"" + password + "\"}";
    }

    // SEC-IAM-011 AC-1: no user endpoint changes a user that holds a role the actor lacks
    @Test
    public void SEC_IAM_011_AC1_userWritesNeedTheRolesOfTheTarget() throws Exception {
        start();
        String desk = desk("poster");
        String direct = f.user("direct", "owner");
        String undeclared = f.user("undeclared", "auditor");
        String covered = f.user("covered", "editor"); // posts:write is covered by posts:*, the role is not held
        String grouped = f.user("grouped", "poster");
        f.groups.addMember("owners", grouped);
        String off = f.user("off", "owner");
        f.base.setEnabled(off, false);
        for (String id : new String[] {direct, undeclared, covered, grouped, off}) {
            AuthUser before = f.stored(id);
            for (String patch : PATCHES) {
                if (!(id.equals(off) && patch.contains("enabled"))) { // disabling a disabled user changes nothing
                    assertRefused(before.getUsername() + " " + patch, desk, "PATCH", USERS + id, patch);
                }
            }
            assertRefused(before.getUsername() + " delete", desk, "DELETE", USERS + id, null);
            assertRefused(before.getUsername() + " lockout", desk, "DELETE", USERS + id + "/lockout", null);
            AuthUser after = f.stored(id);
            assertEquals(before.getUsername(), after.getUsername());
            assertEquals(before.getPasswordHash(), after.getPasswordHash());
            assertEquals(before.getRoles(), after.getRoles());
            assertEquals(before.getAttributes(), after.getAttributes());
            assertEquals(before.isEnabled(), after.isEnabled());
        }
        assertRefused("enable", desk, "PATCH", USERS + off, "{\"enabled\":true}");
        assertFalse(f.stored(off).isEnabled());
    }

    // SEC-IAM-011 AC-2: neither do the key endpoints and the removal of a member
    @Test
    public void SEC_IAM_011_AC2_keysAndMembersNeedTheRolesOfTheTarget() throws Exception {
        start();
        String desk = desk();
        String boss = f.user("boss", "owner");
        String key = f.auth.apiKeys().issue(boss, "own", null, "posts:read").getKey().getId();
        f.groups.addMember("team", boss);
        String pw = "pw-" + f.stored(desk).getUsername();
        assertRefused("issue", desk, "POST", KEYS, issue(boss, pw).replace("[]", "[\"auth-users:read\"]"));
        assertRefused("revoke", desk, "DELETE", KEYS + "/" + key, null);
        assertRefused("remove", desk, "DELETE", GROUPS + "team/members/" + boss, null);
        assertEquals(1, keys.rows.size());
        assertEquals(AdminFixture.set("team"), f.groups.groupsOfUser(boss));
    }

    // SEC-IAM-011 AC-3: a group delete or an edge removal takes no role away that the actor lacks
    @Test
    public void SEC_IAM_011_AC3_groupWritesNeedTheRolesOfTheMembers() throws Exception {
        start();
        String desk = desk();
        String holder = desk("owner");
        f.groups.addParent("team", "owners");
        assertEquals("nobody is affected", 204, f.call("DELETE", GROUPS + "team/parents/owners", desk, null).status());
        f.groups.addParent("team", "owners");
        f.groups.addMember("team", f.user("bob"));
        assertRefused("edge", desk, "DELETE", GROUPS + "team/parents/owners", null);
        assertRefused("group", desk, "DELETE", GROUPS + "owners", null);
        assertRefused("child group", desk, "DELETE", GROUPS + "team", null);
        assertTrue(f.groups.groupExists("owners") && f.groups.groupExists("team"));
        int traversals = f.groups.traversals.get();
        assertEquals(204, f.call("DELETE", GROUPS + "team/parents/owners", holder, null).status());
        assertEquals(204, f.call("DELETE", GROUPS + "owners", holder, null).status());
        assertEquals("a holder skips the count", traversals, f.groups.traversals.get());
    }

    // SEC-IAM-011 AC-4: holding the roles, directly or through a group, or * is enough, and additions are not compared
    @Test
    public void SEC_IAM_011_AC4_whoHoldsTheRolesMayWrite() throws Exception {
        start();
        String byGroup = desk("poster", "editor");
        f.groups.addMember("owners", byGroup);
        String root = f.user("root", "admin");
        int n = 0;
        for (String actor : new String[] {desk("owner", "poster", "editor"), byGroup, root}) {
            String boss = f.user("boss" + n, "owner", "editor");
            f.groups.addMember("team", boss);
            for (String patch : PATCHES) {
                ClientResponse r = f.call("PATCH", USERS + boss, actor, patch.replace("renamed", "renamed" + n));
                assertEquals(patch + r.text(), 200, r.status());
                f.base.setRoles(boss, AdminFixture.set("owner", "editor"));
                f.base.setEnabled(boss, true);
            }
            String pw = "pw-" + f.stored(actor).getUsername();
            ClientResponse issued = f.call("POST", KEYS, actor, issue(boss, pw).replace("[]", "[\"auth-users:read\"]"));
            assertEquals(issued.text(), 201, issued.status());
            assertEquals(204, f.call("DELETE", KEYS + "/" + keys.listByOwner(boss).get(0).getId(), actor, null)
                    .status());
            assertEquals(204, f.call("DELETE", USERS + boss + "/lockout", actor, null).status());
            assertEquals(204, f.call("DELETE", GROUPS + "team/members/" + boss, actor, null).status());
            assertEquals(204, f.call("DELETE", USERS + boss, actor, null).status());
            n++;
        }
        String desk = desk("reader");
        String boss = f.user("boss", "owner");
        assertEquals("a held role added", 200,
                f.call("PATCH", USERS + boss, desk, "{\"roles\":[\"owner\",\"reader\"]}").status());
        assertEquals("a member added", 204, f.call("PUT", GROUPS + "team/members/" + boss, desk, null).status());
        assertEquals("the actor's own row", 200, f.call("PATCH", USERS + desk, desk, PATCHES[2]).status());
        assertTrue("the app is trusted", f.auth.users().delete(boss));
    }

    // SEC-IAM-011 AC-5: an API key holds no role without a scope, whatever its owner holds
    @Test
    public void SEC_IAM_011_AC5_aKeyHoldsNoScopelessRole() throws Exception {
        start();
        String root = f.user("root", "admin");
        String key = f.auth.apiKeys().issue(root, "ci", null, "auth-users:write", "posts:read").getPlainKey();
        String boss = f.user("boss", "owner");
        String bob = f.user("bob", "reader");
        assertEquals(403, disable(key, boss).status());
        assertTrue(f.stored(boss).isEnabled());
        assertEquals(200, disable(key, bob).status());
        String desk = f.auth.apiKeys().issue(desk(), "ci", null, "auth-users:write", "posts:read").getPlainKey();
        assertEquals("the owner lacks the role", 403, disable(desk, f.user("amy", "auditor")).status());
    }

    private ClientResponse disable(String key, String target) {
        return f.adapter.send(ClientRequest.json("PATCH", USERS + target, "{\"enabled\":false}")
                .header("Authorization", "ApiKey " + key));
    }

    // SEC-IAM-011 AC-6
    @Test
    public void SEC_IAM_011_AC6_docsStateTheRule() throws Exception {
        assertTrue(Wave9KeyAuthTest.read("docs/api/auth.md").contains("대상이 지금 가진 역할도 행위자가 모두 갖고 있거나"));
        assertTrue(Wave9KeyAuthTest.read("docs/api/en/auth.md").contains("must also hold every role the target holds now"));
    }
}
