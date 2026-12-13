package com.mckenziejdan.slackminecraft;

import com.slack.api.model.block.ContextBlock;
import com.slack.api.model.block.LayoutBlock;
import com.slack.api.model.block.SectionBlock;
import com.slack.api.model.block.composition.MarkdownTextObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * One outgoing Slack message. Slack shows the blocks in the channel. It uses the text for notifications and
 * screen readers, so a message with blocks still has text.
 *
 * @param text     plain text before Slack escaping
 * @param username the sender name, or null for the bot
 * @param icon     the sender image URL, or null for the default
 * @param onlyFor  the Slack user who sees the message, or null when the whole channel sees it
 * @param layout   builds the blocks from the escaped text; an empty list shows the text as a normal message
 */
record SlackMessage(String text, String username, String icon, String onlyFor,
                    Function<String, List<LayoutBlock>> layout) {
    // Slack rejects a message when the text of one block is too long. Its limit is 3000 characters.
    static final int MAX_BLOCK_TEXT = 2000;

    /** A normal message. */
    static SlackMessage chat(String text, String username, String icon) {
        return new SlackMessage(text, username, icon, null, slackText -> List.of());
    }

    /** A small grey message, so that frequent notices do not hide the chat. */
    static SlackMessage notice(String text, String username, String icon) {
        return new SlackMessage(text, username, icon, null,
                slackText -> slackText.length() > MAX_BLOCK_TEXT ? List.of() : List.of(small(slackText)));
    }

    /** A message from the bot that only one Slack user sees. */
    static SlackMessage privateReply(String slackId, String text) {
        return new SlackMessage(text, null, null, slackId, slackText -> List.of());
    }

    static SlackMessage playerList(List<String> names) {
        if (names.isEmpty()) return chat("Nobody is online right now.", null, null);
        String count = names.size() + (names.size() == 1 ? " player online" : " players online");
        return fromBot(count + ": " + String.join(", ", names), List.of(
                SectionBlock.builder().text(markdown("*" + count + "*")).build(),
                small(joinNames(names))));
    }

    /** {@code tps} holds the averages over 1, 5 and 15 minutes, or is null when the server does not report them. */
    static SlackMessage status(int players, int maxPlayers, double[] tps, long usedMegabytes, long maxMegabytes) {
        String playerCount = players + " of " + maxPlayers;
        String memory = usedMegabytes + " of " + maxMegabytes + " MB used";
        String currentTps = tps == null ? "Not available on this server" : oneDecimal(tps[0]);
        List<LayoutBlock> blocks = new ArrayList<>();
        blocks.add(SectionBlock.builder().text(markdown("*Server status*")).fields(List.of(
                markdown("*Players*\n" + playerCount),
                markdown("*TPS*\n" + currentTps),
                markdown("*Memory*\n" + memory))).build());
        if (tps != null) blocks.add(small("TPS over 5 min: " + oneDecimal(tps[1]) + ", over 15 min: "
                + oneDecimal(tps[2]) + ". 20 is full speed."));
        return fromBot("Server status. Players: " + playerCount + ". TPS: " + currentTps + ". Memory: " + memory + ".",
                blocks);
    }

    List<LayoutBlock> blocks(String slackText) {
        return layout.apply(slackText);
    }

    private static SlackMessage fromBot(String text, List<LayoutBlock> blocks) {
        return new SlackMessage(text, null, null, null, slackText -> blocks);
    }

    // Code formatting keeps Slack from reading the underscores in a name as italics.
    private static String joinNames(List<String> names) {
        StringBuilder joined = new StringBuilder();
        for (int i = 0; i < names.size(); i++) {
            String next = (i == 0 ? "" : ", ") + "`" + MessageFormatter.toSlack(names.get(i), Map.of()) + "`";
            if (joined.length() + next.length() > MAX_BLOCK_TEXT) return joined + " and " + (names.size() - i) + " more";
            joined.append(next);
        }
        return joined.toString();
    }

    private static String oneDecimal(double value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }

    private static ContextBlock small(String text) {
        return ContextBlock.builder().elements(List.of(markdown(text))).build();
    }

    private static MarkdownTextObject markdown(String text) {
        return MarkdownTextObject.builder().text(text).build();
    }
}
