package com.aquarius.feature.permissions;

import com.aquarius.feature.whitelist.PlayerEntry;
import com.aquarius.feature.whitelist.PlayerListsManager;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public final class WhitelistMigration {
    private WhitelistMigration() {}

    public record Result(int controlAdded, int spectateAdded, int skipped, List<String> details) {
        public int total() { return controlAdded + spectateAdded; }
    }

    public static Result run(final PlayerListsManager lists, final PermissionsConfig cfg, final boolean apply) {
        return run(lists.getWhitelist().entries(), lists.getSpectatorWhitelist().entries(), cfg, apply);
    }

    public static Result run(final List<PlayerEntry> whitelist, final List<PlayerEntry> spectators,
                             final PermissionsConfig cfg, final boolean apply) {
        final Set<UUID> planned = new HashSet<>(cfg.users.keySet());
        final List<String> details = new ArrayList<>();
        int control = 0, spectate = 0, skipped = 0;

        for (final PlayerEntry e : whitelist) {
            if (!planned.add(e.getUuid())) { skipped++; continue; }
            details.add(e.getUsername() + " → user (control)");
            if (apply) cfg.users.put(e.getUuid(), new UserAssignment(e.getUsername(), "user"));
            control++;
        }
        for (final PlayerEntry e : spectators) {
            if (!planned.add(e.getUuid())) { skipped++; continue; }
            details.add(e.getUsername() + " → guest (spectate)");
            if (apply) {
                final UserAssignment ua = new UserAssignment(e.getUsername(), "guest");
                ua.connectMode = "spectate";
                ua.grants.add("connect.spectate");
                cfg.users.put(e.getUuid(), ua);
            }
            spectate++;
        }
        return new Result(control, spectate, skipped, details);
    }
}
