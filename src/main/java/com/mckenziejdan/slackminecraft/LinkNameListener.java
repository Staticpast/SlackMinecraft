package com.mckenziejdan.slackminecraft;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

/** Keeps the stored name of a linked player current. Runs on the server thread. */
final class LinkNameListener implements Listener {
    private final AccountLinks links;

    LinkNameListener(AccountLinks links) {
        this.links = links;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        links.refreshName(event.getPlayer().getUniqueId(), event.getPlayer().getName());
    }
}
