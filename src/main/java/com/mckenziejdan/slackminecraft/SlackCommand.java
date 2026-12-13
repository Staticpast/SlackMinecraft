package com.mckenziejdan.slackminecraft;

import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.HoverEvent;
import net.md_5.bungee.api.chat.TextComponent;
import net.md_5.bungee.api.chat.hover.content.Text;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.util.StringUtil;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Handles {@code /slack}. Each sub-command checks its own permission, because {@code plugin.yml} sets none on
 * the command. The {@code ignore} sub-command goes to {@link IgnoreCommand}, which checks the admin
 * permission itself. All methods run on the server thread.
 */
final class SlackCommand implements CommandExecutor, TabCompleter {
    static final String LINK_PERMISSION = "slackminecraft.link";
    private static final String ADMIN_PERMISSION = "slackminecraft.admin";

    private final IgnoreCommand ignoreCommand;
    private final AccountLinks links;
    private final boolean slackEnabled;

    SlackCommand(IgnoreCommand ignoreCommand, AccountLinks links, boolean slackEnabled) {
        this.ignoreCommand = ignoreCommand;
        this.links = links;
        this.slackEnabled = slackEnabled;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String subCommand = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        switch (subCommand) {
            case "ignore" -> ignoreCommand.onCommand(sender, command, label, args);
            case "link" -> link(sender, args);
            case "unlink" -> unlink(sender, args);
            default -> sendUsage(sender, label);
        }
        return true;
    }

    private void link(CommandSender sender, String[] args) {
        Player player = linkPlayer(sender);
        if (player == null) return;
        if (args.length != 1) {
            sender.sendMessage(ChatColor.RED + "Usage: /slack link");
            return;
        }
        if (!slackEnabled) {
            sender.sendMessage(ChatColor.RED + "Slack is not connected on this server.");
            return;
        }
        AccountLinks.Issued issued = links.issueCode(player.getUniqueId(), player.getName());
        switch (issued.outcome()) {
            case ISSUED -> {
                player.spigot().sendMessage(linkInstruction("!link " + issued.code()));
                sender.sendMessage(ChatColor.YELLOW + "The code works once and expires in 10 minutes. Anyone in the channel can see it.");
            }
            case ALREADY_LINKED -> sender.sendMessage(ChatColor.RED + "You are already linked to a Slack account. Run /slack unlink first.");
            case UNAVAILABLE -> sender.sendMessage(unavailable());
        }
    }

    private static TextComponent linkInstruction(String slackCommand) {
        TextComponent copyable = new TextComponent(slackCommand);
        copyable.setColor(net.md_5.bungee.api.ChatColor.WHITE);
        copyable.setUnderlined(true);
        copyable.setClickEvent(new ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, slackCommand));
        copyable.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, new Text("Click to copy")));
        TextComponent instruction = new TextComponent("Click to copy, then post in the connected Slack channel: ");
        instruction.setColor(net.md_5.bungee.api.ChatColor.GREEN);
        instruction.addExtra(copyable);
        return instruction;
    }

    private void unlink(CommandSender sender, String[] args) {
        Player player = linkPlayer(sender);
        if (player == null) return;
        if (args.length != 1) {
            sender.sendMessage(ChatColor.RED + "Usage: /slack unlink");
            return;
        }
        switch (links.unlinkPlayer(player.getUniqueId()).outcome()) {
            case REMOVED -> sender.sendMessage(ChatColor.GREEN + "Your Slack account is no longer linked.");
            case NOT_LINKED -> sender.sendMessage(ChatColor.YELLOW + "You have no linked Slack account.");
            case UNAVAILABLE -> sender.sendMessage(unavailable());
        }
    }

    /** Returns the sending player, or null after telling the sender why the command cannot run. */
    private Player linkPlayer(CommandSender sender) {
        if (!sender.hasPermission(LINK_PERMISSION)) {
            sender.sendMessage(ChatColor.RED + "You do not have permission to use this command.");
            return null;
        }
        if (!(sender instanceof Player player)) {
            sender.sendMessage(ChatColor.RED + "Only players can link a Slack account.");
            return null;
        }
        return player;
    }

    private static String unavailable() {
        return ChatColor.RED + "Account linking is unavailable. Ask a server administrator to check the server log.";
    }

    private void sendUsage(CommandSender sender, String label) {
        List<String> usage = new ArrayList<>();
        if (sender.hasPermission(LINK_PERMISSION)) usage.add("link|unlink");
        if (sender.hasPermission(ADMIN_PERMISSION)) usage.add("ignore <add|remove|list> [playername|uuid]");
        if (usage.isEmpty()) {
            sender.sendMessage(ChatColor.RED + "You do not have permission to use this command.");
            return;
        }
        for (String line : usage) sender.sendMessage(ChatColor.RED + "Usage: /" + label + " " + line);
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            List<String> possibilities = new ArrayList<>();
            if (sender.hasPermission(LINK_PERMISSION)) possibilities.addAll(List.of("link", "unlink"));
            if (sender.hasPermission(ADMIN_PERMISSION)) possibilities.add("ignore");
            List<String> completions = new ArrayList<>();
            StringUtil.copyPartialMatches(args[0], possibilities, completions);
            Collections.sort(completions);
            return completions;
        }
        if (args.length > 1 && args[0].equalsIgnoreCase("ignore")) {
            return ignoreCommand.onTabComplete(sender, command, alias, args);
        }
        return List.of();
    }
}
