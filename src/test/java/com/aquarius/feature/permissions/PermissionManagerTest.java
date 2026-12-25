package com.aquarius.feature.permissions;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PermissionManagerTest {

    private static final UUID OWNER = UUID.randomUUID();

    private PermissionManager mgr(PermissionsConfig cfg) {
        return new PermissionManager(cfg, () -> OWNER);
    }

    private UserAssignment user(PermissionsConfig cfg, String name, String role) {
        UUID id = UUID.randomUUID();
        UserAssignment ua = new UserAssignment(name, role);
        cfg.users.put(id, ua);
        return ua;
    }

    private UUID uuidOf(PermissionsConfig cfg, UserAssignment ua) {
        return cfg.users.entrySet().stream().filter(e -> e.getValue() == ua).findFirst().orElseThrow().getKey();
    }

    @Test
    void unknownSubjectIsNoneAndDeniedEverything() {
        var cfg = new PermissionsConfig();
        var mgr = mgr(cfg);
        Subject s = mgr.resolve(UUID.randomUUID(), "Stranger");
        assertSame(Role.NONE, s.role());
        assertFalse(s.allows("pearl.pull"));
        assertFalse(s.allows("module.killaura"));
        assertFalse(mgr.canConnect(s));
    }

    @Test
    void ownerIsAlwaysAdminEvenWithEmptyConfig() {
        var cfg = new PermissionsConfig();
        cfg.roles.clear();
        cfg.groups.clear();
        var mgr = mgr(cfg);
        Subject s = mgr.resolve(OWNER, "Me");
        assertTrue(s.owner());
        assertSame(Role.ADMIN, s.role());
        assertTrue(s.allows("anything.at.all"));
        assertTrue(mgr.canConnect(s));
    }

    @Test
    void guestGetsPearlPullOnlyAndCannotConnectByDefault() {
        var cfg = new PermissionsConfig();
        var ua = user(cfg, "Guesty", "guest");
        var mgr = mgr(cfg);
        Subject s = mgr.resolve(uuidOf(cfg, ua), "Guesty");
        assertSame(Role.GUEST, s.role());
        assertTrue(s.allows("pearl.pull"));
        assertFalse(s.allows("module.killaura"));
        assertFalse(s.allows("connect.spectate"));
        assertFalse(mgr.canConnect(s));
    }

    @Test
    void capabilityGroupExpandsForGrantedUser() {
        var cfg = new PermissionsConfig();
        var ua = user(cfg, "Fighter", "user");
        ua.grants.add("group.combat");
        var mgr = mgr(cfg);
        Subject s = mgr.resolve(uuidOf(cfg, ua), "Fighter");
        assertTrue(s.allows("module.killaura"));
        assertTrue(s.allows("module.autototem"));
        assertTrue(s.allows("pearl.pull"));
        assertFalse(s.allows("module.aquariusminer"));
    }

    @Test
    void operatorGetsAllPresetModulesButNotAdminExclusive() {
        var cfg = new PermissionsConfig();
        var ua = user(cfg, "Op", "operator");
        var mgr = mgr(cfg);
        Subject s = mgr.resolve(uuidOf(cfg, ua), "Op");
        assertTrue(s.allows("module.killaura"));
        assertTrue(s.allows("module.aquariusminer"));
        assertTrue(s.allows("module.elytrapilot"));
        assertTrue(s.allows("connect.control"));
        assertFalse(s.allows("module.coordobfuscation"));
        assertFalse(s.allows("module.spammer"));
        assertFalse(s.allows("module.visualrange"));
        assertFalse(s.allows("command.manage"));
    }

    @Test
    void rolesAreHierarchical() {
        var cfg = new PermissionsConfig();
        var op = user(cfg, "Op", "operator");
        var mgr = mgr(cfg);
        Subject s = mgr.resolve(uuidOf(cfg, op), "Op");
        assertTrue(s.allows("pearl.pull"));
        assertTrue(s.allows("action.move"));
        assertTrue(s.allows("connect.control"));
        assertTrue(s.allows("module.killaura"));

        var u = user(cfg, "U", "user");
        Subject us = mgr.resolve(uuidOf(cfg, u), "U");
        assertTrue(us.allows("pearl.pull"));
        assertTrue(us.allows("connect.control"));
        assertFalse(us.allows("module.killaura"));
        assertFalse(us.allows("command.info"));
    }

    @Test
    void presetGroupsUseRealCommandNames() {
        var cfg = new PermissionsConfig();
        var u = user(cfg, "Crafter", "user");
        u.grants.add("group.crafting");
        u.grants.add("group.movement");
        var mgr = mgr(cfg);
        Subject s = mgr.resolve(uuidOf(cfg, u), "Crafter");
        assertTrue(s.allows("module.trader"));
        assertTrue(s.allows("module.pathfinder"));
        assertTrue(s.allows("module.pearldrop"));
        assertFalse(s.allows("module.killaura"));
    }

    @Test
    void adminWildcardImpliesEverything() {
        var cfg = new PermissionsConfig();
        var ua = user(cfg, "Boss", "admin");
        var mgr = mgr(cfg);
        Subject s = mgr.resolve(uuidOf(cfg, ua), "Boss");
        assertTrue(s.allows("module.coordobfuscation"));
        assertTrue(s.allows("command.manage"));
        assertTrue(s.allows("perms.whatever"));
    }

    @Test
    void denyBeatsGrant() {
        var cfg = new PermissionsConfig();
        var ua = user(cfg, "Op", "operator");
        ua.denies.add("module.killaura");
        var mgr = mgr(cfg);
        Subject s = mgr.resolve(uuidOf(cfg, ua), "Op");
        assertTrue(s.allows("module.autototem"));
        assertFalse(s.allows("module.killaura"));
    }

    @Test
    void wildcardDenyRemovesAWholeNamespace() {
        var cfg = new PermissionsConfig();
        var ua = user(cfg, "Boss", "admin");
        ua.denies.add("module.*");
        var mgr = mgr(cfg);
        Subject s = mgr.resolve(uuidOf(cfg, ua), "Boss");
        assertFalse(s.allows("module.killaura"));
        assertTrue(s.allows("command.manage"));
    }

    @Test
    void connectGatingHonoursMinConnectRoleAndConnectPerm() {
        var cfg = new PermissionsConfig();
        var u = user(cfg, "User", "user");
        var mgr = mgr(cfg);
        assertTrue(mgr.canConnect(mgr.resolve(uuidOf(cfg, u), "User")));

        cfg.roles.put("viewer", List.of("connect.spectate", "pearl.pull"));
        var v = user(cfg, "Viewer", "viewer");
        assertFalse(mgr.canConnect(mgr.resolve(uuidOf(cfg, v), "Viewer")));
    }

    @Test
    void tokenResolvesToItsUserAndUnknownTokenIsNull() {
        var cfg = new PermissionsConfig();
        var ua = user(cfg, "ApiUser", "user");
        String plaintext = "s3cr3t-token";
        ua.tokens.add(PermissionManager.sha256Hex(plaintext));
        var mgr = mgr(cfg);

        Subject s = mgr.resolveToken(plaintext);
        assertEquals("ApiUser", s.name());
        assertSame(Role.USER, s.role());
        assertTrue(s.allows("pearl.pull"));

        assertNull(mgr.resolveToken("wrong-token"));
        assertNull(mgr.resolveToken(""));
        assertNull(mgr.resolveToken(null));
    }

    @Test
    void trustedSubjectAllowsEverythingAndNoneAllowsNothing() {
        Subject trusted = Subject.allPermissions("console");
        assertTrue(trusted.allows("command.manage"));
        assertTrue(trusted.allows("module.coordobfuscation"));
        assertTrue(trusted.allows("anything.at.all"));
        Subject none = Subject.none("ghost");
        assertFalse(none.allows("pearl.pull"));
        assertFalse(none.allows("command.info"));
    }

    @Test
    void connectModePreferenceIsCarried() {
        var cfg = new PermissionsConfig();
        var ua = user(cfg, "Spec", "operator");
        ua.connectMode = "spectate";
        var mgr = mgr(cfg);
        Subject s = mgr.resolve(uuidOf(cfg, ua), "Spec");
        assertTrue(s.wantsSpectate());
    }
}
