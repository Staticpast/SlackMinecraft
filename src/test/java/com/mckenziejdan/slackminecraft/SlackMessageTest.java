package com.mckenziejdan.slackminecraft;

import com.slack.api.util.json.GsonFactory;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class SlackMessageTest {
    private static String json(SlackMessage message) {
        return GsonFactory.createSnakeCase().toJson(message.blocks(message.text()));
    }

    @Test
    void noticeBecomesAContextBlock() {
        String json = json(SlackMessage.notice("_Joined the game_", "Steve", null));
        assertTrue(json.contains("\"type\":\"context\""), json);
        assertTrue(json.contains("\"type\":\"mrkdwn\",\"text\":\"_Joined the game_\""), json);
    }

    @Test
    void noticeThatIsTooLongForABlockStaysANormalMessage() {
        assertEquals("[]", json(SlackMessage.notice("a".repeat(SlackMessage.MAX_BLOCK_TEXT + 1), null, null)));
    }

    @Test
    void playerListCountsPlayersAndEscapesNames() {
        SlackMessage one = SlackMessage.playerList(List.of("Steve"));
        assertEquals("1 player online: Steve", one.text());
        String json = json(SlackMessage.playerList(List.of("_Zed_", "<!channel>")));
        assertTrue(json.contains("*2 players online*"), json);
        assertFalse(json.contains("<!channel>") || json.contains("\\u003c!channel"), json);
        assertTrue(json.contains("`_Zed_`"), json);
        assertEquals("[]", json(SlackMessage.playerList(List.of())));
    }

    @Test
    void longPlayerListStaysWithinTheSlackLimitAndCountsTheRest() {
        List<String> names = IntStream.range(0, 500).mapToObj(i -> "Player_Number_%03d".formatted(i)).toList();
        String json = json(SlackMessage.playerList(names));
        assertTrue(json.length() < 3000, "length " + json.length());
        int shown = json.split("Player_Number_", -1).length - 1;
        assertTrue(json.contains(" and " + (500 - shown) + " more"), json);
    }

    @Test
    void statusShowsTpsOnlyWhenTheServerReportsIt() {
        SlackMessage paper = SlackMessage.status(2, 20, new double[]{20, 19.96, 18.5}, 512, 4096);
        assertEquals("Server status. Players: 2 of 20. TPS: 20.0. Memory: 512 of 4096 MB used.", paper.text());
        assertTrue(json(paper).contains("*Players*\\n2 of 20") && json(paper).contains("*TPS*\\n20.0"), json(paper));
        assertTrue(json(paper).contains("5 min: 20.0, over 15 min: 18.5"), json(paper));
        SlackMessage spigot = SlackMessage.status(0, 20, null, 512, 4096);
        assertTrue(json(spigot).contains("Not available on this server"));
        assertFalse(json(spigot).contains("15 min"));
    }
}
