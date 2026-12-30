package com.snoworca.naruserve.utils.auth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientRequest;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse;
import com.snoworca.naruserve.utils.auth.audit.AuditEvent;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Test;

/** Which roles an admin write may hand out (SEC-IAM-009) and concurrent group writes (SEC-IAM-010). */
public class RoleGrantRuleTest {

    private AdminFixture f = new AdminFixture();
    private final ExecutorService threads = Executors.newCachedThreadPool();

    @After
    public void stop() {
        threads.shutdownNow();
        f.stop();
    }

    /** The shared policy with {@code owner}, a declared role that confers no scope. */
    private Auth.Builder ownerRole(Auth.Builder b) {
        return b.roles(AdminFixture.policy().role("owner").build());
    }

    private int roles(String target, String actor, String roles) throws Exception {
        return f.call("PATCH", "/auth/admin/users/" + target, actor, "{\"roles\":[" + roles + "]}").status();
    }

    private ClientResponse create(String name, String actor, String role) throws Exception {
        return f.call("POST", "/auth/admin/users", actor, "{\"username\":\"" + name
                + "\",\"password\":\"a-long-password-1\",\"roles\":[\"" + role + "\"]}");
    }

    private long denied(String actor) {
        long n = 0;
        for (AuditEvent e : f.audit) {
            n += e.getType().equals(AuditEvent.GRANT_DENIED) && actor.equals(e.getActorId()) ? 1 : 0;
        }
        return n;
    }

    // SEC-IAM-009 AC-1: a role without a scope and an undeclared role are refused, nothing is written
    @Test
    public void SEC_IAM_009_AC1_aRoleTheActorLacksIsRefused() throws Exception {
        f.start(this::ownerRole);
        String desk = f.user("desk", "usersall");
        String bob = f.user("bob");
        long events = 0;
        for (String role : new String[] {"owner", "undeclared"}) {
            ClientResponse r = create("new-" + role, desk, role);
            assertEquals(role, 403, r.status());
            assertEquals("insufficient_scope", AuthTestSupport.code(r));
            assertNull(f.base.findByUsername("new-" + role));
            assertEquals(++events, denied(desk));
            assertEquals(role, 403, roles(bob, desk, "\"" + role + "\""));
            assertTrue(f.stored(bob).getRoles().isEmpty());
            assertEquals(++events, denied(desk));
        }
    }

    // SEC-IAM-009 AC-2: an actor that holds the role, itself or through a group, and the built-in admin may grant it
    @Test
    public void SEC_IAM_009_AC2_aHeldRoleMayBeGranted() throws Exception {
        f.start(this::ownerRole);
        String root = f.user("root", "admin");
        String direct = f.user("direct", "usersall", "owner");
        String byGroup = f.user("bygroup", "usersall");
        f.groups.confer("owners", "owner");
        f.groups.addMember("owners", byGroup);
        assertEquals(200, roles(f.user("a"), direct, "\"owner\""));
        assertEquals(200, roles(f.user("b"), byGroup, "\"owner\""));
        assertEquals(200, roles(f.user("c"), root, "\"owner\",\"undeclared\",\"editor\""));
        assertEquals(201, create("d", root, "undeclared").status());
        assertEquals("the scope rule still holds", 403, roles(f.user("e"), direct, "\"owner\",\"editor\""));
    }

    // SEC-IAM-009 AC-3: a role the target keeps needs no grant
    @Test
    public void SEC_IAM_009_AC3_aKeptRoleNeedsNoGrant() throws Exception {
        f.start(this::ownerRole);
        String desk = f.user("desk", "usersall", "reader");
        String bob = f.user("bob", "owner");
        assertEquals(200, roles(bob, desk, "\"owner\",\"reader\""));
        assertEquals(AdminFixture.set("owner", "reader"), f.stored(bob).getRoles());
    }

    // SEC-IAM-009 AC-4: roles that arrive through a group membership or a group edge follow the same rule
    @Test
    public void SEC_IAM_009_AC4_rolesOfGroupsFollowTheRule() throws Exception {
        f.start(this::ownerRole);
        f.groups.confer("owners", "owner").confer("below").confer("team");
        f.groups.addParent("below", "owners");
        String desk = f.user("desk", "groupswriter");
        String holder = f.user("holder", "groupswriter", "owner");
        String bob = f.user("bob");
        f.groups.addMember("team", bob);
        assertEquals(403, f.call("PUT", "/auth/admin/groups/owners/members/" + bob, desk, null).status());
        assertEquals(403, f.call("PUT", "/auth/admin/groups/below/members/" + bob, desk, null).status());
        assertEquals(403, f.call("PUT", "/auth/admin/groups/team/parents/owners", desk, null).status());
        assertEquals(403, f.call("PUT", "/auth/admin/groups/team/parents/below", desk, null).status());
        assertEquals(AdminFixture.set("team"), f.groups.groupsOfUser(bob));
        assertEquals(204, f.call("PUT", "/auth/admin/groups/team/parents/below", holder, null).status());
        assertEquals("already conferred", 204,
                f.call("PUT", "/auth/admin/groups/team/parents/owners", desk, null).status());
        assertEquals(204, f.call("PUT", "/auth/admin/groups/owners/members/" + bob, desk, null).status());
    }

    // SEC-IAM-009 AC-4: an API key never grants a role without a scope, whatever its owner holds
    @Test
    public void SEC_IAM_009_AC4_aKeyGrantsNoScopelessRole() throws Exception {
        f.start(b -> ownerRole(b).apiKeys(new AdminFixture.ListKeys()).allowAdminScopesOnApiKeys(true));
        String root = f.user("root", "admin");
        String key = f.auth.apiKeys().issue(root, "ci", null, "auth-users:write", "posts:read").getPlainKey();
        String bob = f.user("bob");
        assertEquals(403, byKey(key, bob, "owner").status());
        assertEquals(200, byKey(key, bob, "reader").status());
    }

    private ClientResponse byKey(String key, String target, String role) {
        return f.adapter.send(ClientRequest.json("PATCH", "/auth/admin/users/" + target, "{\"roles\":[\"" + role
                + "\"]}").header("Authorization", "ApiKey " + key));
    }

    /** Groups whose first membersOf(team) after {@link #arm} waits, as a slow store would. */
    private static final class Slow extends AdminFixture.RoleGroups {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch go = new CountDownLatch(1);
        volatile boolean armed;

        @Override
        public Set<String> membersOf(String groupId) {
            Set<String> read = super.membersOf(groupId);
            if (armed && groupId.equals("team")) {
                armed = false;
                entered.countDown();
                try {
                    go.await(1, TimeUnit.SECONDS); // the other write runs now, or waits for this one
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return read;
        }
    }

    // SEC-IAM-010 AC-1: a member add and a parent add at the same time never give the user the roles of the parent
    @Test(timeout = 30_000)
    public void SEC_IAM_010_AC1_concurrentGroupWritesGrantNothing() throws Exception {
        Slow groups = new Slow();
        f.start(b -> b.groups(groups));
        groups.confer("writers", "editor").confer("team");
        String desk = f.user("desk", "groupswriter");
        String bob = f.user("bob");
        groups.armed = true;
        Future<ClientResponse> edge = threads.submit(
                () -> f.call("PUT", "/auth/admin/groups/team/parents/writers", desk, null));
        assertTrue(groups.entered.await(10, TimeUnit.SECONDS));
        Future<ClientResponse> member = threads.submit(() -> {
            ClientResponse r = f.call("PUT", "/auth/admin/groups/team/members/" + bob, desk, null);
            groups.go.countDown();
            return r;
        });
        int a = edge.get(20, TimeUnit.SECONDS).status();
        int b = member.get(20, TimeUnit.SECONDS).status();
        assertTrue(a + " and " + b, a == 403 || b == 403);
        assertFalse(f.auth.grants().rolesOf(f.stored(bob)).contains("editor"));
    }

    // SEC-IAM-010 AC-2: on one node a parent may be added to an empty group, and the later member add is refused
    @Test
    public void SEC_IAM_010_AC2_anEmptyGroupMayGetAParent() throws Exception {
        f.start();
        f.groups.confer("writers", "editor").confer("team");
        String desk = f.user("desk", "groupswriter");
        assertEquals(204, f.call("PUT", "/auth/admin/groups/team/parents/writers", desk, null).status());
        assertEquals(403, f.call("PUT", "/auth/admin/groups/team/members/" + f.user("bob"), desk, null).status());
    }

    // SEC-IAM-010 AC-3: with several nodes the parent is judged even for an empty group
    @Test
    public void SEC_IAM_010_AC3_severalNodesAlwaysJudgeTheEdge() throws Exception {
        f = new AdminFixture(base -> new com.snoworca.naruserve.utils.auth.user.ForwardingUserStore(base) {
            @Override
            public boolean supportsAtomicFieldWrites() {
                return true; // one process writes it here
            }
        });
        AppStores db = new AppStores();
        f.preInstall = app -> app.trustProxyCidrs("10.0.0.0/8");
        f.start(b -> b.deployment(Deployment.MULTI_INSTANCE).refreshTokens(db.refreshTokens())
                .loginThrottle(db.loginThrottle()).deviceTrust(db.deviceTrust()));
        f.groups.confer("writers", "editor").confer("team");
        String desk = f.user("desk", "groupswriter");
        String root = f.user("root", "admin");
        assertEquals(403, f.call("PUT", "/auth/admin/groups/team/parents/writers", desk, null).status());
        assertEquals(204, f.call("PUT", "/auth/admin/groups/team/parents/writers", root, null).status());
    }
}
