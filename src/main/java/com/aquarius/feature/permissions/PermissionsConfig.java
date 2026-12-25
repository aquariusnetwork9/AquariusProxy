package com.aquarius.feature.permissions;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class PermissionsConfig {
    public boolean enabled = false;
    public String defaultRole = "none";
    public String minConnectRole = "guest";
    public Map<String, List<String>> groups = new LinkedHashMap<>();
    public Map<String, List<String>> roles = new LinkedHashMap<>();
    public Map<UUID, UserAssignment> users = new LinkedHashMap<>();

    public final ApiConfig api = new ApiConfig();

    public static class ApiConfig {
        public boolean enabled = false;
        public String bindHost = "127.0.0.1";
        public int port = 2480;
        public int requestsPerMinutePerToken = 60;
    }

    public PermissionsConfig() {
        seedDefaultGroups();
        seedDefaultRoles();
    }

    private void seedDefaultGroups() {
        groups.put("movement", list("action.move", "action.interact", "module.pathfinder", "module.boat"));
        groups.put("travel", list("module.elytrapilot"));
        groups.put("combat", list("module.killaura", "module.autototem", "module.autoeat", "module.automend",
            "module.autoarmor", "module.autoomen", "module.spook", "module.autorespawn", "module.spawnpatrol", "module.basepatrol",
            "module.whispercontrol"));
        groups.put("crafting", list("module.trader", "module.villagerroller", "module.pearldrop", "module.aquariusminer",
            "module.kitmaker", "module.enchanter", "module.stashscanner", "module.orderfiller", "module.regear",
            "module.litematica"));
        groups.put("automation", list("module.antiafk", "module.autofish", "module.autodrop", "module.tasks"));
        groups.put("chat", list("module.autoreply", "module.extrachat", "module.chathistory", "module.click"));
        groups.put("utility", list("module.antikick", "module.antileak", "module.autodisconnect", "module.sessiontimelimit",
            "module.activehours", "module.requeue", "module.queuewarning"));
        groups.put("system", list("module.bridge", "module.autodetectmodule", "module.autoloadmodule", "module.autoreconnect"));
    }

    private void seedDefaultRoles() {
        roles.put("guest", list("pearl.pull"));
        roles.put("user", list("connect.control", "action.move", "action.chat"));
        roles.put("operator", list("command.info", "command.module", "action.*", "pearl.*",
            "group.movement", "group.travel", "group.combat", "group.crafting", "group.automation",
            "group.chat", "group.utility", "group.system"));
        roles.put("admin", list("*"));
    }

    private static List<String> list(String... items) {
        return new ArrayList<>(List.of(items));
    }
}
