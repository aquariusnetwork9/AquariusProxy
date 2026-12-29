package com.aquarius.command;

import com.aquarius.command.api.ApiCommandSource;
import com.aquarius.command.api.CommandContext;
import com.aquarius.command.api.CommandSource;
import com.aquarius.command.api.CommandSources;
import com.aquarius.command.api.DiscordCommandContext;
import com.aquarius.command.impl.PermsCommand;
import com.aquarius.feature.permissions.Role;
import com.aquarius.feature.permissions.Subject;
import com.aquarius.feature.tasks.CommandAction;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.CommandNode;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import static com.aquarius.Globals.COMMAND;
import static com.aquarius.Globals.CONFIG;
import static org.junit.jupiter.api.Assertions.*;

class OwnerCommandsTest {
    private static final String MANAGER = "111111111111111111";
    private static final String OTHER = "222222222222222222";

    private final CommandDispatcher<CommandContext> dispatcher = new CommandDispatcher<>();
    private boolean rbac;
    private String roleId;

    @BeforeEach
    void setup() {
        rbac = CONFIG.server.permissions.enabled;
        roleId = CONFIG.discord.accountOwnerRoleId;
        CONFIG.discord.accountOwnerRoleId = "333333333333333333," + MANAGER;
        dispatcher.register(new PermsCommand().register());
    }

    @AfterEach
    void reset() {
        CONFIG.server.permissions.enabled = rbac;
        CONFIG.discord.accountOwnerRoleId = roleId;
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void discordNeedsManagerRole(boolean rbacOn) {
        CONFIG.server.permissions.enabled = rbacOn;
        assertAllowed(discord(MANAGER));
        assertAllowed(discord(OTHER, MANAGER));
        assertDenied(discord(OTHER));
        assertDenied(discord());
        CONFIG.discord.accountOwnerRoleId = "";
        assertDenied(discord(MANAGER));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void tasksDeniedAndTerminalAllowed(boolean rbacOn) {
        CONFIG.server.permissions.enabled = rbacOn;
        assertDenied(from(new CommandAction.CommandActionSource()));
        assertAllowed(from(CommandSources.TERMINAL));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void apiTokenNeedsManage(boolean rbacOn) {
        CONFIG.server.permissions.enabled = rbacOn;
        assertAllowed(from(new ApiCommandSource(subject(Role.ADMIN, "*"))));
        assertDenied(from(new ApiCommandSource(subject(Role.OPERATOR, "command.info", "command.module", "action.*"))));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void inGameWithoutSessionDenied(boolean rbacOn) {
        CONFIG.server.permissions.enabled = rbacOn;
        assertDenied(from(CommandSources.PLAYER));
        assertDenied(from(CommandSources.SPECTATOR));
    }

    @Test
    void everyOwnerCommandStaysClosedWithRbacOn() {
        CONFIG.server.permissions.enabled = false;
        var discordOff = denied(discord(OTHER));
        var managerOff = denied(discord(MANAGER));
        var tasksOff = denied(from(new CommandAction.CommandActionSource()));
        CONFIG.server.permissions.enabled = true;
        assertEquals(discordOff, denied(discord(OTHER)));
        assertEquals(managerOff, denied(discord(MANAGER)));
        assertEquals(tasksOff, denied(from(new CommandAction.CommandActionSource())));
        for (var name : List.of("perms", "kick", "auth", "shutdown", "server", "whitelist add", "spectator")) {
            assertTrue(discordOff.contains(name), name);
            assertFalse(managerOff.contains(name), name);
            assertTrue(tasksOff.contains(name), name);
        }
        System.out.println("owner nodes checked: " + discordOff.size());
    }

    private static Set<String> denied(CommandContext ctx) {
        var out = new TreeSet<String>();
        for (var command : COMMAND.getCommands()) collect(command.register().build(), "", ctx, out);
        return out;
    }

    private static void collect(CommandNode<CommandContext> node, String path, CommandContext ctx, Set<String> out) {
        var name = path + node.getName();
        if (!node.canUse(ctx)) out.add(name);
        for (var child : node.getChildren()) collect(child, name + " ", ctx, out);
    }

    private boolean parses(CommandContext ctx) {
        var parse = dispatcher.parse("perms status", ctx);
        return parse.getExceptions().isEmpty() && !parse.getReader().canRead();
    }

    private void assertAllowed(CommandContext ctx) {
        assertTrue(parses(ctx));
        assertNull(ctx.getEmbed().title());
    }

    private void assertDenied(CommandContext ctx) {
        assertFalse(parses(ctx));
    }

    private static CommandContext from(CommandSource source) {
        return CommandContext.create("perms status", source);
    }

    private static Subject subject(Role role, String... granted) {
        return new Subject(UUID.randomUUID(), "token", role, Set.of(granted), Set.of(), "none", "control", false);
    }

    private static CommandContext discord(String... roleIds) {
        List<?> roles = List.of(roleIds).stream()
            .map(id -> stub(net.dv8tion.jda.api.entities.Role.class, Map.of("getId", id)))
            .toList();
        var member = stub(Member.class, Map.of("getRoles", roles));
        var user = stub(User.class, Map.of("getName", "someone"));
        var message = stub(Message.class, Map.of("getMember", member, "getAuthor", user));
        return DiscordCommandContext.create("perms status", new MessageReceivedEvent(stub(JDA.class, Map.of()), 0, message));
    }

    private static <T> T stub(Class<T> type, Map<String, Object> values) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            var value = values.get(method.getName());
            if (value != null) return value;
            if (method.getReturnType() == long.class) return 0L;
            if (method.getReturnType() == int.class) return 0;
            if (method.getReturnType() == boolean.class) return false;
            return null;
        }));
    }
}
