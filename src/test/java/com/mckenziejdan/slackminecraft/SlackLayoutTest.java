package com.mckenziejdan.slackminecraft;

import com.slack.api.model.block.LayoutBlock;
import com.slack.api.util.json.GsonFactory;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class SlackLayoutTest {
    private static String json(List<LayoutBlock> blocks) {
        return GsonFactory.createSnakeCase().toJson(blocks);
    }

    @Test
    void noticeBecomesAContextBlock() {
        String json = json(SlackLayout.QUIET.blocks("_Joined the game_"));
        assertTrue(json.contains("\"type\":\"context\""), json);
        assertTrue(json.contains("\"type\":\"mrkdwn\",\"text\":\"_Joined the game_\""), json);
    }

    @Test
    void noticeThatIsTooLongForABlockStaysANormalMessage() {
        assertTrue(SlackLayout.QUIET.blocks("a".repeat(SlackLayout.MAX_BLOCK_TEXT + 1)).isEmpty());
    }

    @Test
    void playerNamesCannotAddSlackFormattingOrMentions() {
        assertEquals("`_Zed_`, `&lt;!channel&gt;`", SlackLayout.joinNames(List.of("_Zed_", "<!channel>")));
    }

    @Test
    void longPlayerListStaysWithinTheBlockLimitAndCountsTheRest() {
        List<String> names = IntStream.range(0, 500).mapToObj(i -> "Player_Number_%03d".formatted(i)).toList();
        String joined = SlackLayout.joinNames(names);
        assertTrue(joined.length() < 3000);
        int shown = joined.split("`, `").length;
        assertTrue(joined.endsWith(" and " + (500 - shown) + " more"), joined);
    }

    @Test
    void statusShowsTpsOnlyWhenTheServerReportsIt() {
        String paper = json(SlackLayout.status(2, 20, new double[]{20, 19.96, 18.5}, 512, 4096).blocks(""));
        assertTrue(paper.contains("*Players*\\n2 of 20") && paper.contains("*TPS*\\n20.0"), paper);
        assertTrue(paper.contains("5 min: 20.0, over 15 min: 18.5"), paper);
        List<LayoutBlock> spigot = SlackLayout.status(0, 20, null, 512, 4096).blocks("");
        assertEquals(1, spigot.size());
        assertTrue(json(spigot).contains("Not available on this server"));
    }
}
