package com.mckenziejdan.slackminecraft;

import com.slack.api.model.block.ContextBlock;
import com.slack.api.model.block.LayoutBlock;
import com.slack.api.model.block.SectionBlock;
import com.slack.api.model.block.composition.MarkdownTextObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Builds the Slack blocks for a message. Slack shows the blocks in the channel. It uses the message text for
 * notifications and screen readers, so every message still needs text.
 */
@FunctionalInterface
interface SlackLayout {
    // Slack rejects a message when the text of one block is too long. Its limit is 3000 characters.
    int MAX_BLOCK_TEXT = 2000;

    /** Receives the message text after Slack escaping. An empty list shows the text as a normal message. */
    List<LayoutBlock> blocks(String slackText);

    /** Shows the text as a normal message. */
    SlackLayout PLAIN = slackText -> List.of();

    /** Shows the text small and grey, so that frequent notices do not hide the chat. */
    SlackLayout QUIET = slackText -> slackText.length() > MAX_BLOCK_TEXT ? List.of() : List.of(small(slackText));

    static SlackLayout playerList(List<String> names) {
        return slackText -> List.of(
                SectionBlock.builder().text(markdown("*" + playerCount(names.size()) + "*")).build(),
                small(joinNames(names)));
    }

    /** {@code tps} holds the averages over 1, 5 and 15 minutes, or is null when the server does not report them. */
    static SlackLayout status(int players, int maxPlayers, double[] tps, long usedMegabytes, long maxMegabytes) {
        return slackText -> {
            List<LayoutBlock> blocks = new ArrayList<>();
            blocks.add(SectionBlock.builder().text(markdown("*Server status*")).fields(List.of(
                    markdown("*Players*\n" + players + " of " + maxPlayers),
                    markdown("*TPS*\n" + (tps == null ? "Not available on this server" : oneDecimal(tps[0]))),
                    markdown("*Memory*\n" + usedMegabytes + " of " + maxMegabytes + " MB used"))).build());
            if (tps != null) blocks.add(small("TPS over 5 min: " + oneDecimal(tps[1]) + ", over 15 min: "
                    + oneDecimal(tps[2]) + ". 20 is full speed."));
            return blocks;
        };
    }

    static String playerCount(int count) {
        return count + (count == 1 ? " player online" : " players online");
    }

    /** Joins names for Slack. Code formatting keeps Slack from reading the underscores in a name as italics. */
    static String joinNames(List<String> names) {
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
