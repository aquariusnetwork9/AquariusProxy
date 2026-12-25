package com.aquarius.feature.permissions;

import java.util.Set;
import java.util.UUID;

public record Subject(
    UUID uuid,
    String name,
    Role role,
    Set<String> granted,
    Set<String> denied,
    String pearlScope,
    String connectMode,
    boolean owner
) {
    public static Subject allPermissions(String name) {
        return new Subject(null, name, Role.ADMIN, Set.of("*"), Set.of(), "self", "control", true);
    }

    public static Subject none(String name) {
        return new Subject(null, name, Role.NONE, Set.of(), Set.of(), "none", "control", false);
    }

    public boolean allows(String permission) {
        if (owner) return true;
        if (!impliedBy(granted, permission)) return false;
        return !impliedBy(denied, permission);
    }

    public boolean wantsSpectate() {
        return "spectate".equalsIgnoreCase(connectMode);
    }

    static boolean impliedBy(Set<String> held, String required) {
        if (held.contains(required) || held.contains("*")) return true;
        for (String h : held) {
            if (implies(h, required)) return true;
        }
        return false;
    }

    static boolean implies(String granted, String required) {
        if (granted.equals("*") || granted.equals(required)) return true;
        if (granted.endsWith(".*")) {
            String prefix = granted.substring(0, granted.length() - 1);
            return required.startsWith(prefix);
        }
        return false;
    }
}
