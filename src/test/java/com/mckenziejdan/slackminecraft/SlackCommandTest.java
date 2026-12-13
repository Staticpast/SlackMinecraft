package com.mckenziejdan.slackminecraft;

import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.ClickEvent;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SlackCommandTest {
    private static final UUID STEVE = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private final SlackMinecraft plugin = mock(SlackMinecraft.class);
    private final SlackBot bot = mock(SlackBot.class);
    private final Command command = mock(Command.class);
    private final YamlConfiguration config = new YamlConfiguration();
    @TempDir Path directory;
    private AccountLinks links;
    private SlackCommand handler;

    @BeforeEach
    void setUp() {
        config.set(ConfigConstants.OPTIONS_IGNORED_PLAYERS, List.of());
        when(plugin.getConfig()).thenReturn(config);
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        links = new AccountLinks(directory.resolve("links.yml"), Logger.getAnonymousLogger());
        handler = new SlackCommand(new IgnoreCommand(plugin, new PlayerListener(plugin, bot)), links, true);
    }

    private static Player player(boolean link, boolean admin) {
        Player player = mock(Player.class);
        Player.Spigot spigot = mock(Player.Spigot.class);
        when(player.spigot()).thenReturn(spigot);
        when(player.getUniqueId()).thenReturn(STEVE);
        when(player.getName()).thenReturn("Steve");
        when(player.hasPermission("slackminecraft.link")).thenReturn(link);
        when(player.hasPermission("slackminecraft.admin")).thenReturn(admin);
        return player;
    }

    private boolean run(CommandSender sender, String... args) {
        return handler.onCommand(sender, command, "slack", args);
    }

    private static String said(CommandSender sender) {
        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(sender, atLeastOnce()).sendMessage(text.capture());
        return String.join("\n", text.getAllValues());
    }

    private static List<String> codes(Player player) {
        ArgumentCaptor<BaseComponent> message = ArgumentCaptor.forClass(BaseComponent.class);
        verify(player.spigot(), atLeastOnce()).sendMessage(message.capture());
        return message.getAllValues().stream().map(sent -> {
            BaseComponent copyable = sent.getExtra().getFirst();
            ClickEvent click = copyable.getClickEvent();
            assertEquals(ClickEvent.Action.COPY_TO_CLIPBOARD, click.getAction());
            assertEquals(copyable.toPlainText(), click.getValue());
            assertTrue(click.getValue().matches("!link [A-Z0-9]{6}"), click.getValue());
            return click.getValue().substring("!link ".length());
        }).toList();
    }

    @Test
    void playerWithLinkPermissionGetsACodeToCopyIntoSlack() {
        Player player = player(true, false);
        assertTrue(run(player, "link"));
        assertEquals(AccountLinks.RedeemOutcome.LINKED, links.redeem("U1", codes(player).getFirst()).outcome());
        assertEquals("Steve", links.playerName("U1"));
    }

    @Test
    void secondLinkCommandIssuesANewCodeAndInvalidatesTheOldOne() {
        Player player = player(true, false);
        run(player, "link");
        run(player, "link");
        List<String> codes = codes(player);
        assertEquals(2, codes.size());
        assertEquals(AccountLinks.RedeemOutcome.INVALID_CODE, links.redeem("U1", codes.get(0)).outcome());
        assertEquals(AccountLinks.RedeemOutcome.LINKED, links.redeem("U1", codes.get(1)).outcome());
    }

    @Test
    void linkIsRefusedWithoutPermissionOrFromTheConsoleOrWhenAlreadyLinked() {
        Player denied = player(false, false);
        run(denied, "link");
        assertTrue(said(denied).contains("permission"));
        CommandSender console = mock(CommandSender.class);
        when(console.hasPermission(anyString())).thenReturn(true);
        run(console, "link");
        assertTrue(said(console).contains("Only players"));
        Player linked = player(true, false);
        run(linked, "link");
        links.redeem("U1", codes(linked).getFirst());
        Player again = player(true, false);
        run(again, "link");
        assertTrue(said(again).contains("/slack unlink"));
        verifyNoInteractions(again.spigot());
    }

    @Test
    void unlinkRemovesTheLinkAndReportsWhenThereIsNone() {
        Player player = player(true, false);
        run(player, "unlink");
        assertTrue(said(player).contains("no linked"));
        links.redeem("U1", links.issueCode(STEVE, "Steve").code());
        Player second = player(true, false);
        run(second, "unlink");
        assertNull(links.byPlayer(STEVE));
        assertTrue(said(second).contains("no longer linked"));
    }

    @Test
    void linkIsRefusedWhenSlackIsDisabled() {
        handler = new SlackCommand(new IgnoreCommand(plugin, new PlayerListener(plugin, bot)), links, false);
        Player player = player(true, false);
        run(player, "link");
        assertTrue(said(player).contains("not connected"));
    }

    @Test
    void linkPermissionDoesNotOpenIgnore() {
        Player ordinary = player(true, false);
        try (var bukkit = mockStatic(Bukkit.class)) {
            for (String[] args : List.of(new String[]{"ignore", "add", STEVE.toString()},
                    new String[]{"IGNORE", "remove", STEVE.toString()}, new String[]{"ignore", "list"}, new String[]{"ignore"})) {
                assertTrue(run(ordinary, args));
            }
            bukkit.verifyNoInteractions();
        }
        verify(plugin, never()).saveConfig();
        assertEquals(List.of(), config.getStringList(ConfigConstants.OPTIONS_IGNORED_PLAYERS));
        assertTrue(said(ordinary).contains("permission"));
    }

    @Test
    void adminWithoutLinkPermissionCanIgnoreButNotLink() {
        Player admin = player(false, true);
        run(admin, "ignore", "add", STEVE.toString());
        verify(plugin).saveConfig();
        run(admin, "link");
        assertNull(links.byPlayer(STEVE));
        assertNull(links.issueCode(STEVE, "Steve").link());
        assertTrue(said(admin).contains("permission"));
    }

    @Test
    void tabCompletionShowsOnlyWhatTheSenderMayUse() {
        Player ordinary = player(true, false);
        assertEquals(List.of("link", "unlink"), handler.onTabComplete(ordinary, command, "slack", new String[]{""}));
        assertEquals(List.of("unlink"), handler.onTabComplete(ordinary, command, "slack", new String[]{"u"}));
        assertEquals(List.of(), handler.onTabComplete(ordinary, command, "slack", new String[]{"i"}));
        assertEquals(List.of(), handler.onTabComplete(ordinary, command, "slack", new String[]{"ignore", ""}));
        assertEquals(List.of(), handler.onTabComplete(ordinary, command, "slack", new String[]{"link", ""}));

        Player admin = player(true, true);
        assertEquals(List.of("ignore", "link", "unlink"), handler.onTabComplete(admin, command, "slack", new String[]{""}));
        assertEquals(List.of("add", "list", "remove"), handler.onTabComplete(admin, command, "slack", new String[]{"ignore", ""}));

        Player adminOnly = player(false, true);
        assertEquals(List.of("ignore"), handler.onTabComplete(adminOnly, command, "slack", new String[]{""}));

        Player nobody = player(false, false);
        assertEquals(List.of(), handler.onTabComplete(nobody, command, "slack", new String[]{""}));
    }

    @Test
    void usageListsOnlyWhatTheSenderMayUse() {
        Player ordinary = player(true, false);
        run(ordinary);
        String text = said(ordinary);
        assertTrue(text.contains("link|unlink"));
        assertFalse(text.contains("ignore"));
    }
}
