package com.mckenziejdan.slackminecraft;

import com.slack.api.Slack;
import com.slack.api.SlackConfig;
import com.slack.api.bolt.App;
import com.slack.api.bolt.AppConfig;
import com.slack.api.bolt.socket_mode.SocketModeApp;
import com.slack.api.methods.MethodsClient;
import com.slack.api.methods.SlackApiException;
import com.slack.api.model.event.MessageEvent;
import com.slack.api.socket_mode.SocketModeClient;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.util.IllegalFormatException;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

public class SlackBot {
    interface ConnectionFactory {
        Slack createSlack(SlackConfig config);
        SocketModeApp createSocket(String appToken, App app) throws IOException;
    }

    private static final ConnectionFactory CONNECTIONS = new ConnectionFactory() {
        public Slack createSlack(SlackConfig config) { return Slack.getInstance(config); }
        public SocketModeApp createSocket(String appToken, App app) throws IOException {
            return new SocketModeApp(appToken, app, SocketModeClient.Backend.JavaWebSocket);
        }
    };

    private static final String LINKING_UNAVAILABLE = "Account linking is not available right now. Ask a server administrator to check the server log.";

    private final SlackMinecraft plugin;
    private final SlackDirectory directory = new SlackDirectory();
    private final AccountLinks links;
    private final ArrayBlockingQueue<SlackDelivery.Message> outgoing = new ArrayBlockingQueue<>(256);
    private final AtomicBoolean stopping = new AtomicBoolean();
    private final AtomicLong lastQueueWarning = new AtomicLong();
    private final String botToken;
    private final String appToken;
    private final String channel;
    private final String botName;
    private final String botIcon;
    private final String playerIconFallback;
    private final String connectedMessage;
    private final String disconnectedMessage;
    private final String incomingFormat;
    private final long refreshMinutes;
    private final boolean debug;
    private final Thread worker;
    private final ConnectionFactory connections;
    private volatile String channelId;
    private volatile boolean connected;
    // Network resources are owned and closed by the worker, including during startup failure.
    private Slack slack;
    private SocketModeApp socket;
    private MethodsClient api;
    private SlackDelivery delivery;

    public SlackBot(SlackMinecraft plugin, String botToken, String appToken, String channel, AccountLinks links) {
        this(plugin, botToken, appToken, channel, links, CONNECTIONS);
    }

    SlackBot(SlackMinecraft plugin, String botToken, String appToken, String channel, AccountLinks links,
             ConnectionFactory connections) {
        this.connections = connections;
        this.links = links;
        this.plugin = plugin;
        this.botToken = botToken;
        this.appToken = appToken;
        this.channel = channel;
        var config = plugin.getConfig();
        botName = config.getString(ConfigConstants.I18N_BOT_NAME, "Minecraft");
        botIcon = config.getString(ConfigConstants.SLACK_ICON, "");
        playerIconFallback = config.getString(ConfigConstants.SLACK_PLAYER_ICON_FALLBACK, "");
        connectedMessage = config.getString(ConfigConstants.I18N_CONNECTED, ":large_green_circle: Server online");
        disconnectedMessage = config.getString(ConfigConstants.I18N_DISCONNECTED, ":red_circle: Server offline");
        incomingFormat = validateFormat(config.getString(ConfigConstants.I18N_SLACK_TO_MINECRAFT_FORMAT, "[Slack] <%s> %s"));
        refreshMinutes = config.getLong(ConfigConstants.SLACK_CACHE_REFRESH_MINUTES, 60);
        debug = config.getBoolean(ConfigConstants.SLACK_DEBUG);
        worker = new Thread(this::run, "SlackMinecraft-relay");
        worker.setDaemon(true);
    }

    public void start() {
        worker.start();
    }

    private String validateFormat(String format) {
        try {
            String.format(format, "player", "message");
            return format;
        } catch (IllegalFormatException e) {
            plugin.getLogger().warning("Invalid i18n.slackToMinecraftFormat; using [Slack] <%s> %s.");
            return "[Slack] <%s> %s";
        }
    }

    private void run() {
        try {
            SlackConfig config = new SlackConfig();
            config.setHttpClientCallTimeoutMillis(5000);
            config.setHttpClientReadTimeoutMillis(5000);
            config.setStatsEnabled(false);
            slack = connections.createSlack(config);
            api = slack.methods(botToken);
            channelId = directory.findChannel(api, channel);
            delivery = new SlackDelivery(api, directory,
                    new SlackDelivery.Settings(channelId, botName, botIcon, playerIconFallback, debug),
                    plugin.getLogger(), stopping::get);
            if (stopping.get()) return;
            refreshUsers();
            if (stopping.get()) return;
            App app = new App(AppConfig.builder().slack(slack).singleTeamBotToken(botToken).build());
            app.event(MessageEvent.class, (payload, ctx) -> {
                handleIncoming(payload.getEvent());
                return ctx.ack();
            });
            socket = connections.createSocket(appToken, app);
            for (int attempt = 1; !stopping.get(); attempt++) {
                try {
                    socket.startAsync();
                    break;
                } catch (InterruptedException e) {
                    throw e;
                } catch (Exception e) {
                    if (attempt == 3) throw e;
                    plugin.getLogger().warning("Slack connection failed; retrying in five seconds.");
                    TimeUnit.SECONDS.sleep(5);
                }
            }
            if (stopping.get()) return;
            connected = true;
            plugin.getLogger().info("Connected to Slack Socket Mode.");
            delivery.send(new SlackDelivery.Message(connectedMessage, SlackLayout.QUIET));
            long nextRefresh = System.nanoTime() + TimeUnit.MINUTES.toNanos(Math.max(1, refreshMinutes));
            while (!stopping.get()) {
                SlackDelivery.Message message = outgoing.poll(1, TimeUnit.SECONDS);
                if (message != null) delivery.send(message);
                if (refreshMinutes > 0 && System.nanoTime() >= nextRefresh) {
                    refreshUsers();
                    nextRefresh = System.nanoTime() + TimeUnit.MINUTES.toNanos(refreshMinutes);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            // Exception bodies can contain HTTP tokens or private message content.
            plugin.getLogger().severe("Slack relay stopped (" + e.getClass().getSimpleName()
                    + "). Check tokens, channel membership, scopes and network access, then restart.");
        } finally {
            stopping.set(true);
            outgoing.clear();
            Thread.interrupted(); // Allow bounded network cleanup after an interrupted queue wait.
            try {
                if (connected && delivery != null && !disconnectedMessage.isBlank()) {
                    delivery.sendOffline(disconnectedMessage);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                connected = false;
                closeResources();
            }
        }
    }

    private void refreshUsers() {
        try {
            directory.refresh(api);
        } catch (IOException | SlackApiException e) {
            plugin.getLogger().warning("Could not refresh Slack users; keeping the previous cache. Check users:read and Slack availability.");
        }
    }

    void handleIncoming(MessageEvent event) {
        if (stopping.get() || !connected || event == null || event.getSubtype() != null
                || event.getBotId() != null || event.getUser() == null || event.getText() == null
                || !channelId.equals(event.getChannel())) return;
        String message = event.getText();
        String command = message.trim().toLowerCase(Locale.ROOT);
        // Never forward account commands to Minecraft, including malformed ones. They can carry a link code.
        if (command.startsWith("!link") || command.startsWith("!unlink")) {
            handleAccountCommand(event.getUser(), message.trim());
            return;
        }
        // Queue only Minecraft work here: the Socket Mode callback must acknowledge promptly.
        try {
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                if (stopping.get()) return;
                switch (message.trim().toLowerCase(Locale.ROOT)) {
                    case "!list" -> {
                        List<String> names = plugin.getServer().getOnlinePlayers().stream().map(Player::getName)
                                .sorted(String.CASE_INSENSITIVE_ORDER).toList();
                        enqueue(names.isEmpty() ? new SlackDelivery.Message("Nobody is online right now.", SlackLayout.PLAIN)
                                : new SlackDelivery.Message(SlackLayout.playerCount(names.size()) + ": " + String.join(", ", names),
                                        SlackLayout.playerList(names)));
                    }
                    case "!tps", "!status" -> enqueue(serverStatus());
                    default -> {
                        // Translate color codes only in the administrator-controlled format.
                        String format = ChatColor.translateAlternateColorCodes('&', incomingFormat);
                        String text = MessageFormatter.toMinecraft(message, this::displayName);
                        plugin.getServer().broadcastMessage(String.format(format,
                                ChatColor.stripColor(displayName(event.getUser())), ChatColor.stripColor(text)));
                    }
                }
            });
        } catch (org.bukkit.plugin.IllegalPluginAccessException ignored) {
            // The server disabled the plugin while a Socket Mode callback was in flight.
        }
    }

    /** A linked Slack user appears under the linked Minecraft name. Other users keep their Slack name. */
    private String displayName(String slackId) {
        String linked = links.playerName(slackId);
        return linked != null ? linked : directory.userName(slackId);
    }

    // Runs on the Socket Mode callback thread. It never reads Bukkit state. Replies go through the outgoing queue.
    private void handleAccountCommand(String slackId, String text) {
        String[] words = text.split("\\s+");
        boolean link = words[0].equalsIgnoreCase("!link");
        boolean unlink = words[0].equalsIgnoreCase("!unlink");
        if (link && words.length == 2) {
            handleLink(slackId, words[1]);
        } else if (unlink && words.length == 1) {
            handleUnlink(slackId);
        } else {
            replyOnlyTo(slackId, unlink ? "To remove your link, post `!unlink` on its own."
                    : "To link your account, run `/slack link` in Minecraft, then post the `!link` code here.");
        }
    }

    private void handleLink(String slackId, String code) {
        AccountLinks.Redeemed result = links.redeem(slackId, code);
        AccountLinks.Link link = result.link();
        switch (result.outcome()) {
            case LINKED -> {
                sendMessage(":link: " + directory.userName(slackId) + " is now linked to `" + link.name()
                        + "`. Their messages appear under that name in Minecraft. To undo this, post `!unlink`.", null, null);
                tellPlayer(link.player(), ChatColor.GREEN + "Slack user " + gameText(directory.userName(slackId))
                        + " is now linked to you. If this is not you, run /slack unlink.");
            }
            case INVALID_CODE -> replyOnlyTo(slackId, "That code is wrong or has expired. Run `/slack link` in Minecraft to get a new one.");
            case LOCKED -> replyOnlyTo(slackId, "Too many wrong codes. Wait 10 minutes, then run `/slack link` in Minecraft to get a new one.");
            case LOCKED_SILENT -> { } // One notice is enough. More replies would fill the outgoing queue.
            case SLACK_ALREADY_LINKED -> replyOnlyTo(slackId, "You are already linked to `" + link.name()
                    + "`. To change this, post `!unlink`, then run `/slack link` in Minecraft to get a new code.");
            case PLAYER_ALREADY_LINKED -> replyOnlyTo(slackId, "That Minecraft player is already linked to another Slack user."
                    + " The player must run `/slack unlink`, then `/slack link` to get a new code.");
            case UNAVAILABLE -> replyOnlyTo(slackId, LINKING_UNAVAILABLE);
        }
    }

    private void handleUnlink(String slackId) {
        AccountLinks.Removed result = links.unlinkSlack(slackId);
        switch (result.outcome()) {
            case REMOVED -> {
                sendMessage(directory.userName(slackId) + " is no longer linked to `" + result.link().name()
                        + "`. Their messages use their Slack name again.", null, null);
                tellPlayer(result.link().player(), ChatColor.YELLOW + "Slack user " + gameText(directory.userName(slackId))
                        + " is no longer linked to you. Run /slack link to link again.");
            }
            case NOT_LINKED -> replyOnlyTo(slackId, "You have no linked Minecraft account. To link one, run `/slack link` in Minecraft.");
            case UNAVAILABLE -> replyOnlyTo(slackId, LINKING_UNAVAILABLE);
        }
    }

    // Errors and help concern one person, so the rest of the channel does not see them.
    private void replyOnlyTo(String slackId, String text) {
        enqueue(new SlackDelivery.Message(text, null, null, SlackLayout.PLAIN, slackId));
    }

    private void tellPlayer(java.util.UUID uuid, String text) {
        try {
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                if (stopping.get()) return;
                Player player = plugin.getServer().getPlayer(uuid);
                if (player != null) player.sendMessage(text);
            });
        } catch (org.bukkit.plugin.IllegalPluginAccessException ignored) {
            // The server disabled the plugin while a Socket Mode callback was in flight.
        }
    }

    // Slack names are untrusted. Remove color introducers and control characters before sending them to a player.
    private static String gameText(String text) {
        return text.replaceAll("[\u00a7\\p{Cntrl}]", "");
    }

    private SlackDelivery.Message serverStatus() {
        double[] tps = null;
        try {
            // Paper exposes getTPS(); Spigot does not. Keep the plugin loadable on both.
            double[] values = (double[]) plugin.getServer().getClass().getMethod("getTPS").invoke(plugin.getServer());
            // Paper can report slightly more than 20 while it catches up.
            if (values.length >= 3) tps = new double[]{Math.min(20, values[0]), Math.min(20, values[1]), Math.min(20, values[2])};
        } catch (ReflectiveOperationException | ClassCastException ignored) {
            // This is an optional Paper extension.
        }
        Runtime runtime = Runtime.getRuntime();
        long used = (runtime.totalMemory() - runtime.freeMemory()) / 1024 / 1024;
        long max = runtime.maxMemory() / 1024 / 1024;
        int players = plugin.getServer().getOnlinePlayers().size();
        int maxPlayers = plugin.getServer().getMaxPlayers();
        String text = "Server status: " + players + " of " + maxPlayers + " players, "
                + (tps == null ? "TPS not available" : String.format(Locale.ROOT, "%.1f TPS", tps[0]))
                + ", " + used + " of " + max + " MB memory used";
        return new SlackDelivery.Message(text, SlackLayout.status(players, maxPlayers, tps, used, max));
    }

    public void sendMessage(String text, String username, String icon) {
        enqueue(new SlackDelivery.Message(text, username, icon, SlackLayout.PLAIN, null));
    }

    /** Sends a notice that Slack shows smaller than chat. */
    public void sendNotice(String text, String username, String icon) {
        enqueue(new SlackDelivery.Message(text, username, icon, SlackLayout.QUIET, null));
    }

    private void enqueue(SlackDelivery.Message message) {
        if (stopping.get() || message.text() == null || message.text().isBlank()) return;
        if (!outgoing.offer(message)) {
            long now = System.nanoTime();
            long previous = lastQueueWarning.get();
            if ((previous == 0 || now - previous > TimeUnit.MINUTES.toNanos(1))
                    && lastQueueWarning.compareAndSet(previous, now)) {
                plugin.getLogger().warning("Slack queue is full (256 messages); dropping new messages until it recovers.");
            }
        }
    }

    public void stop() {
        stopping.set(true);
        worker.interrupt();
        try {
            worker.join(3000);
            if (worker.isAlive()) plugin.getLogger().warning("Slack cleanup is still finishing in the background.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void closeResources() {
        try {
            if (socket != null) {
                var client = socket.getClient();
                try {
                    socket.close();
                } finally {
                    // SocketModeApp.close() disconnects but does not close the client's reconnect scheduler.
                    if (client != null) client.close();
                }
            }
        } catch (Exception e) {
            plugin.getLogger().warning("Could not close the Slack socket cleanly.");
        } finally {
            try {
                if (slack != null) slack.close();
            } catch (Exception e) {
                plugin.getLogger().warning("Could not close the Slack HTTP client cleanly.");
            }
        }
    }
}
