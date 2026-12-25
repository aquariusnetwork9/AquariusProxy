package com.aquarius.feature.permissions;

public enum Role {
    NONE,
    GUEST,
    USER,
    OPERATOR,
    ADMIN;

    public boolean atLeast(Role other) {
        return ordinal() >= other.ordinal();
    }

    public static Role fromString(String s) {
        if (s == null) return NONE;
        for (Role r : values()) {
            if (r.name().equalsIgnoreCase(s.trim())) return r;
        }
        return NONE;
    }

    public String configName() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }
}
