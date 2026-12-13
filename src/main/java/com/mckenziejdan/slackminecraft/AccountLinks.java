package com.mckenziejdan.slackminecraft;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.logging.Logger;
import java.util.random.RandomGenerator;
import java.util.regex.Pattern;

/**
 * Links Slack user IDs to player UUIDs. A link changes display names only.
 *
 * <p>Threading: readers use the immutable {@link Snapshot} and take no lock. Every change, and all pending-code
 * and failed-attempt state, is guarded by {@code lock}. A change writes the file first and publishes the new
 * snapshot only after the write succeeds. The write is a small file and runs on the calling thread, which is
 * the Slack callback thread or the server thread.
 */
final class AccountLinks {
    record Link(String slackId, UUID player, String name) {}

    enum IssueOutcome { ISSUED, ALREADY_LINKED, UNAVAILABLE }

    /** The code is the only secret here. Do not log this record. */
    record Issued(IssueOutcome outcome, String code, Link link) {}

    enum RedeemOutcome { LINKED, INVALID_CODE, LOCKED, LOCKED_SILENT, SLACK_ALREADY_LINKED, PLAYER_ALREADY_LINKED, UNAVAILABLE }

    record Redeemed(RedeemOutcome outcome, Link link) {}

    enum RemoveOutcome { REMOVED, NOT_LINKED, UNAVAILABLE }

    record Removed(RemoveOutcome outcome, Link link) {}

    private record Snapshot(Map<String, Link> bySlack, Map<UUID, Link> byPlayer) {
        static final Snapshot EMPTY = new Snapshot(Map.of(), Map.of());

        static Snapshot of(Map<String, Link> links) {
            Map<UUID, Link> byPlayer = new HashMap<>();
            links.values().forEach(link -> byPlayer.put(link.player(), link));
            return new Snapshot(Map.copyOf(links), Map.copyOf(byPlayer));
        }
    }

    private record Pending(UUID player, String name, long expiresNanos) {}

    private static final class Attempts {
        int failures;
        long windowStartNanos;
    }

    /** Tells a user why linking is off. Slack and Minecraft show the same text. */
    static final String UNAVAILABLE_TEXT = "Account linking is unavailable. Ask a server administrator to check the server log.";
    static final int CODE_LIFETIME_MINUTES = 10;
    static final int FAILURE_WINDOW_MINUTES = 10;
    static final long CODE_LIFETIME_NANOS = TimeUnit.MINUTES.toNanos(CODE_LIFETIME_MINUTES);
    static final long FAILURE_WINDOW_NANOS = TimeUnit.MINUTES.toNanos(FAILURE_WINDOW_MINUTES);
    static final int MAX_FAILURES = 5;
    static final int MAX_PENDING_CODES = 256;
    static final int MAX_TRACKED_USERS = 512;
    static final int CODE_LENGTH = 6;
    // No 0, 1, I, L or O, so players do not confuse characters.
    private static final String ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
    private static final Pattern SLACK_ID = Pattern.compile("[A-Z0-9]{2,32}");
    private static final Pattern UNSAFE_NAME_CHARACTER = Pattern.compile("[^A-Za-z0-9_.\\-]");
    private static final int FILE_VERSION = 1;

    private final Path file;
    private final Logger logger;
    private final LongSupplier nanoTime;
    private final RandomGenerator random;
    private final boolean readable;
    private final Object lock = new Object();
    private volatile Snapshot snapshot = Snapshot.EMPTY;
    // Guarded by lock. Insertion order lets the oldest entry go first when a map is full.
    private final LinkedHashMap<String, Pending> pendingByCode = new LinkedHashMap<>();
    private final Map<UUID, String> codeByPlayer = new HashMap<>();
    private final LinkedHashMap<String, Attempts> attemptsBySlackUser = new LinkedHashMap<>();

    AccountLinks(Path file, Logger logger) {
        this(file, logger, System::nanoTime, new SecureRandom());
    }

    AccountLinks(Path file, Logger logger, LongSupplier nanoTime, RandomGenerator random) {
        this.file = file;
        this.logger = logger;
        this.nanoTime = nanoTime;
        this.random = random;
        Snapshot loaded = load();
        this.readable = loaded != null;
        if (readable) snapshot = loaded;
        else logger.warning("Could not read " + file.getFileName() + ". Account linking is off and the file is not changed."
                + " Fix or remove the file, then restart the server.");
    }

    /** Returns a name that is safe to show in Minecraft and Slack, or null when nothing usable remains. */
    static String cleanName(String raw) {
        if (raw == null) return null;
        String cleaned = UNSAFE_NAME_CHARACTER.matcher(raw).replaceAll("_");
        if (cleaned.length() > 32) cleaned = cleaned.substring(0, 32);
        return cleaned.isEmpty() ? null : cleaned;
    }

    /** Returns the linked player name for a Slack user, or null when the user is not linked. */
    String playerName(String slackId) {
        Link link = slackId == null ? null : snapshot.bySlack().get(slackId);
        return link == null ? null : link.name();
    }

    Issued issueCode(UUID player, String playerName) {
        String name = cleanName(playerName);
        if (!readable || name == null) return new Issued(IssueOutcome.UNAVAILABLE, null, null);
        synchronized (lock) {
            Link existing = snapshot.byPlayer().get(player);
            if (existing != null) return new Issued(IssueOutcome.ALREADY_LINKED, null, existing);
            long now = nanoTime.getAsLong();
            purgeExpiredCodes(now);
            dropCodeOf(player);
            while (pendingByCode.size() >= MAX_PENDING_CODES) {
                Iterator<String> oldest = pendingByCode.keySet().iterator();
                dropCode(oldest.next());
            }
            String code;
            do {
                code = newCode();
            } while (pendingByCode.containsKey(code));
            pendingByCode.put(code, new Pending(player, name, now + CODE_LIFETIME_NANOS));
            codeByPlayer.put(player, code);
            return new Issued(IssueOutcome.ISSUED, code, null);
        }
    }

    /**
     * Uses a code for a Slack user. Every valid code is consumed on first use, even when a conflict then refuses
     * the link. The check and the change happen under one lock, so two users cannot both use one code.
     */
    Redeemed redeem(String slackId, String rawCode) {
        if (!readable || slackId == null || !SLACK_ID.matcher(slackId).matches()) return new Redeemed(RedeemOutcome.UNAVAILABLE, null);
        String code = rawCode == null ? "" : rawCode.trim().toUpperCase(java.util.Locale.ROOT);
        synchronized (lock) {
            long now = nanoTime.getAsLong();
            Attempts attempts = attemptsBySlackUser.get(slackId);
            if (attempts != null && now - attempts.windowStartNanos >= FAILURE_WINDOW_NANOS) {
                attemptsBySlackUser.remove(slackId);
                attempts = null;
            }
            if (attempts != null && attempts.failures >= MAX_FAILURES) return new Redeemed(RedeemOutcome.LOCKED_SILENT, null);
            purgeExpiredCodes(now);
            Pending pending = pendingByCode.get(code);
            if (pending == null) return recordFailure(slackId, attempts, now);
            dropCode(code);
            attemptsBySlackUser.remove(slackId);
            Snapshot current = snapshot;
            Link slackLink = current.bySlack().get(slackId);
            if (slackLink != null) return new Redeemed(RedeemOutcome.SLACK_ALREADY_LINKED, slackLink);
            Link playerLink = current.byPlayer().get(pending.player());
            if (playerLink != null) return new Redeemed(RedeemOutcome.PLAYER_ALREADY_LINKED, playerLink);
            Link created = new Link(slackId, pending.player(), pending.name());
            Map<String, Link> updated = new HashMap<>(current.bySlack());
            updated.put(slackId, created);
            if (!publish(updated)) return new Redeemed(RedeemOutcome.UNAVAILABLE, null);
            return new Redeemed(RedeemOutcome.LINKED, created);
        }
    }

    Removed unlinkPlayer(UUID player) {
        if (!readable) return new Removed(RemoveOutcome.UNAVAILABLE, null);
        synchronized (lock) {
            return remove(snapshot.byPlayer().get(player));
        }
    }

    Removed unlinkSlack(String slackId) {
        if (!readable) return new Removed(RemoveOutcome.UNAVAILABLE, null);
        synchronized (lock) {
            return remove(snapshot.bySlack().get(slackId));
        }
    }

    /** Stores the current player name when it changed. Does nothing for an unlinked player. */
    void refreshName(UUID player, String playerName) {
        String name = cleanName(playerName);
        if (!readable || name == null) return;
        Link existing = snapshot.byPlayer().get(player);
        if (existing == null || existing.name().equals(name)) return;
        synchronized (lock) {
            Link current = snapshot.byPlayer().get(player);
            if (current == null || current.name().equals(name)) return;
            Map<String, Link> updated = new HashMap<>(snapshot.bySlack());
            updated.put(current.slackId(), new Link(current.slackId(), player, name));
            publish(updated);
        }
    }

    // Callers hold the lock.
    private Removed remove(Link existing) {
        if (existing == null) return new Removed(RemoveOutcome.NOT_LINKED, null);
        Map<String, Link> updated = new HashMap<>(snapshot.bySlack());
        updated.remove(existing.slackId());
        if (!publish(updated)) return new Removed(RemoveOutcome.UNAVAILABLE, null);
        return new Removed(RemoveOutcome.REMOVED, existing);
    }

    // Callers hold the lock.
    private Redeemed recordFailure(String slackId, Attempts attempts, long now) {
        if (attempts == null) {
            while (attemptsBySlackUser.size() >= MAX_TRACKED_USERS) {
                attemptsBySlackUser.remove(attemptsBySlackUser.keySet().iterator().next());
            }
            attempts = new Attempts();
            attempts.windowStartNanos = now;
            attemptsBySlackUser.put(slackId, attempts);
        }
        attempts.failures++;
        // redeem() refuses a locked user before this point, so a user gets LOCKED once in a window.
        return new Redeemed(attempts.failures >= MAX_FAILURES ? RedeemOutcome.LOCKED : RedeemOutcome.INVALID_CODE, null);
    }

    // Callers hold the lock.
    private void purgeExpiredCodes(long now) {
        Iterator<Map.Entry<String, Pending>> iterator = pendingByCode.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            if (now - entry.getValue().expiresNanos() >= 0) {
                codeByPlayer.remove(entry.getValue().player(), entry.getKey());
                iterator.remove();
            }
        }
    }

    // Callers hold the lock.
    private void dropCodeOf(UUID player) {
        String code = codeByPlayer.get(player);
        if (code != null) dropCode(code);
    }

    // Callers hold the lock.
    private void dropCode(String code) {
        Pending removed = pendingByCode.remove(code);
        if (removed != null) codeByPlayer.remove(removed.player(), code);
    }

    private String newCode() {
        StringBuilder code = new StringBuilder(CODE_LENGTH);
        for (int i = 0; i < CODE_LENGTH; i++) code.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        return code.toString();
    }

    // Callers hold the lock. The snapshot changes only after the file holds the new links.
    private boolean publish(Map<String, Link> links) {
        try {
            write(links);
        } catch (IOException e) {
            logger.warning("Could not save " + file.getFileName() + " (" + e.getClass().getSimpleName()
                    + "). The link change was not applied.");
            return false;
        }
        snapshot = Snapshot.of(links);
        return true;
    }

    private void write(Map<String, Link> links) throws IOException {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("version", FILE_VERSION);
        for (Link link : links.values()) {
            yaml.set("links." + link.slackId() + ".uuid", link.player().toString());
            yaml.set("links." + link.slackId() + ".name", link.name());
        }
        Path parent = file.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        Path temporary = parent.resolve(file.getFileName() + ".tmp");
        try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            ByteBuffer bytes = ByteBuffer.wrap(yaml.saveToString().getBytes(StandardCharsets.UTF_8));
            while (bytes.hasRemaining()) channel.write(bytes);
            channel.force(true);
        }
        // A crash leaves either the old file or the new file, never a part of one.
        Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    /** Returns null when the file exists and has any content that is not valid. */
    private Snapshot load() {
        if (!Files.exists(file)) return Snapshot.EMPTY;
        try {
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(Files.readString(file, StandardCharsets.UTF_8));
            if (yaml.getInt("version", -1) != FILE_VERSION) return null;
            Map<String, Link> links = new HashMap<>();
            Set<UUID> players = new java.util.HashSet<>();
            ConfigurationSection section = yaml.getConfigurationSection("links");
            if (section != null) {
                for (String slackId : section.getKeys(false)) {
                    ConfigurationSection entry = section.getConfigurationSection(slackId);
                    if (entry == null || !SLACK_ID.matcher(slackId).matches()) return null;
                    UUID player = UUID.fromString(entry.getString("uuid", ""));
                    String name = entry.getString("name", "");
                    if (!name.equals(cleanName(name)) || !players.add(player)) return null;
                    links.put(slackId, new Link(slackId, player, name));
                }
            }
            return Snapshot.of(links);
        } catch (IOException | InvalidConfigurationException | RuntimeException e) {
            return null;
        }
    }
}
