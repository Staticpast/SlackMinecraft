package com.mckenziejdan.slackminecraft;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

import static com.mckenziejdan.slackminecraft.AccountLinks.*;
import static org.junit.jupiter.api.Assertions.*;

class AccountLinksTest {
    private static final UUID STEVE = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID ALEX = UUID.fromString("00000000-0000-0000-0000-000000000002");
    @TempDir Path directory;
    private final AtomicLong clock = new AtomicLong(1_000);
    private Path file;
    private AccountLinks links;

    @BeforeEach
    void setUp() {
        file = directory.resolve("links.yml");
        links = open();
    }

    private AccountLinks open() {
        return new AccountLinks(file, Logger.getAnonymousLogger(), clock::get, new SecureRandom());
    }

    private String code(UUID player, String name) {
        Issued issued = links.issueCode(player, name);
        assertEquals(IssueOutcome.ISSUED, issued.outcome());
        return issued.code();
    }

    @Test
    void codeLinksBothWaysAndSurvivesRestart() {
        Redeemed result = links.redeem("U1", code(STEVE, "Steve"));
        assertEquals(RedeemOutcome.LINKED, result.outcome());
        assertEquals("Steve", links.playerName("U1"));
        assertEquals("U1", links.issueCode(STEVE, "Steve").link().slackId());
        assertFalse(Files.exists(directory.resolve("links.yml.tmp")));

        AccountLinks restarted = open();
        assertEquals("Steve", restarted.playerName("U1"));
        assertEquals(STEVE, restarted.unlinkSlack("U1").link().player());
    }

    @Test
    void codeIsSingleUseAndIgnoresCaseAndSpaces() {
        String code = code(STEVE, "Steve");
        assertEquals(RedeemOutcome.LINKED, links.redeem("U1", "  " + code.toLowerCase() + " ").outcome());
        assertEquals(RedeemOutcome.INVALID_CODE, links.redeem("U2", code).outcome());
        assertNull(links.playerName("U2"));
    }

    @Test
    void codeExpiresAfterTenMinutes() {
        String code = code(STEVE, "Steve");
        clock.addAndGet(AccountLinks.CODE_LIFETIME_NANOS);
        assertEquals(RedeemOutcome.INVALID_CODE, links.redeem("U1", code).outcome());
        assertNull(links.issueCode(STEVE, "Steve").link());
    }

    @Test
    void codeWorksJustBeforeExpiry() {
        String code = code(STEVE, "Steve");
        clock.addAndGet(AccountLinks.CODE_LIFETIME_NANOS - 1);
        assertEquals(RedeemOutcome.LINKED, links.redeem("U1", code).outcome());
    }

    @Test
    void newCodeReplacesTheActiveCodeOfAPlayer() {
        String first = code(STEVE, "Steve");
        String second = code(STEVE, "Steve");
        assertNotEquals(first, second);
        assertEquals(RedeemOutcome.INVALID_CODE, links.redeem("U1", first).outcome());
        assertEquals(RedeemOutcome.LINKED, links.redeem("U1", second).outcome());
    }

    @Test
    void codesUseTheExpectedShape() {
        for (int i = 0; i < 50; i++) assertTrue(code(UUID.randomUUID(), "P").matches("[A-HJKMNP-Z2-9]{6}"));
    }

    @Test
    void storageOfPendingCodesIsBounded() {
        String first = code(UUID.randomUUID(), "First");
        for (int i = 0; i < AccountLinks.MAX_PENDING_CODES; i++) code(UUID.randomUUID(), "P" + i);
        assertEquals(RedeemOutcome.INVALID_CODE, links.redeem("U1", first).outcome());
    }

    @Test
    void fiveWrongCodesLockTheSlackUserEvenForTheRightCode() {
        String right = code(STEVE, "Steve");
        for (int i = 0; i < AccountLinks.MAX_FAILURES - 1; i++) {
            assertEquals(RedeemOutcome.INVALID_CODE, links.redeem("U1", "WRONG" + i).outcome());
        }
        assertEquals(RedeemOutcome.LOCKED, links.redeem("U1", "WRONG9").outcome());
        assertEquals(RedeemOutcome.LOCKED_SILENT, links.redeem("U1", right).outcome());
        // Another Slack user is not affected, and the code was not consumed.
        assertEquals(RedeemOutcome.LINKED, links.redeem("U2", right).outcome());
    }

    @Test
    void lockoutEndsAfterTheWindow() {
        String right = code(STEVE, "Steve");
        for (int i = 0; i < AccountLinks.MAX_FAILURES; i++) links.redeem("U1", "WRONG" + i);
        clock.addAndGet(AccountLinks.FAILURE_WINDOW_NANOS);
        // The first code has expired too, so use a new one.
        assertEquals(RedeemOutcome.INVALID_CODE, links.redeem("U1", right).outcome());
        assertEquals(RedeemOutcome.LINKED, links.redeem("U1", code(STEVE, "Steve")).outcome());
    }

    @Test
    void trackedFailuresAreBounded() {
        for (int i = 0; i < AccountLinks.MAX_TRACKED_USERS + 50; i++) links.redeem("U" + i, "WRONG");
        assertEquals(RedeemOutcome.INVALID_CODE, links.redeem("UNEW", "WRONG").outcome());
    }

    @Test
    void twoSlackUsersRacingForOneCodeLinkOnlyOne() throws Exception {
        for (int round = 0; round < 50; round++) {
            AccountLinks racing = new AccountLinks(directory.resolve("race" + round + ".yml"),
                    Logger.getAnonymousLogger(), clock::get, new SecureRandom());
            String code = racing.issueCode(STEVE, "Steve").code();
            CountDownLatch start = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(8);
            try {
                List<Future<Redeemed>> results = new ArrayList<>();
                for (int i = 0; i < 8; i++) {
                    String user = "U" + i;
                    results.add(pool.submit(() -> { start.await(); return racing.redeem(user, code); }));
                }
                start.countDown();
                int linked = 0;
                for (var result : results) if (result.get(5, TimeUnit.SECONDS).outcome() == RedeemOutcome.LINKED) linked++;
                assertEquals(1, linked);
                long stored = java.util.stream.IntStream.range(0, 8).filter(i -> racing.playerName("U" + i) != null).count();
                assertEquals(1, stored);
            } finally {
                pool.shutdownNow();
            }
        }
    }

    @Test
    void slackUserWithALinkIsRefusedAndTheLinkStays() {
        links.redeem("U1", code(STEVE, "Steve"));
        String alexCode = code(ALEX, "Alex");
        Redeemed refused = links.redeem("U1", alexCode);
        assertEquals(RedeemOutcome.SLACK_ALREADY_LINKED, refused.outcome());
        assertEquals("Steve", refused.link().name());
        assertEquals("Steve", links.playerName("U1"));
        assertNull(links.issueCode(ALEX, "Alex").link());
        // The refused code is spent.
        assertEquals(RedeemOutcome.INVALID_CODE, links.redeem("U2", alexCode).outcome());
    }

    @Test
    void playerWithALinkGetsNoCode() {
        links.redeem("U1", code(STEVE, "Steve"));
        Issued issued = links.issueCode(STEVE, "Steve");
        assertEquals(IssueOutcome.ALREADY_LINKED, issued.outcome());
        assertNull(issued.code());
        assertEquals("U1", issued.link().slackId());
    }

    @Test
    void unlinkFromEitherSideFreesBoth() {
        links.redeem("U1", code(STEVE, "Steve"));
        links.redeem("U2", code(ALEX, "Alex"));
        assertEquals(RemoveOutcome.REMOVED, links.unlinkPlayer(STEVE).outcome());
        assertEquals(RemoveOutcome.NOT_LINKED, links.unlinkPlayer(STEVE).outcome());
        assertEquals(RemoveOutcome.REMOVED, links.unlinkSlack("U2").outcome());
        assertEquals(RemoveOutcome.NOT_LINKED, links.unlinkSlack("U2").outcome());
        assertNull(links.playerName("U1"));
        assertNull(links.playerName("U2"));
        assertEquals(RedeemOutcome.LINKED, links.redeem("U2", code(STEVE, "Steve")).outcome());
        assertNull(open().playerName("U1"));
        assertEquals("Steve", open().playerName("U2"));
    }

    @Test
    void refreshNameStoresTheNewNameOnlyForLinkedPlayers() throws Exception {
        links.redeem("U1", code(STEVE, "Steve"));
        links.refreshName(ALEX, "Alex");
        links.refreshName(STEVE, "Steve2");
        assertEquals("Steve2", links.playerName("U1"));
        assertEquals("Steve2", open().playerName("U1"));
        assertNull(links.issueCode(ALEX, "Alex").link());
        assertFalse(Files.readString(file).contains("Alex"));
    }

    @Test
    void namesThatLookLikeOtherYamlTypesRoundTrip() {
        links.redeem("U1", code(STEVE, "1234"));
        links.redeem("U2", code(ALEX, "true"));
        AccountLinks restarted = open();
        assertEquals("1234", restarted.playerName("U1"));
        assertEquals("true", restarted.playerName("U2"));
    }

    @Test
    void untrustedNamesAreReducedToSafeCharacters() {
        assertEquals("a_b_c_d_e_f", AccountLinks.cleanName("a<b>c`d§e\nf"));
        assertEquals(32, AccountLinks.cleanName("x".repeat(100)).length());
        assertNull(AccountLinks.cleanName(""));
        assertNull(AccountLinks.cleanName(null));
        assertEquals(".Bedrock-1", AccountLinks.cleanName(".Bedrock-1"));
        links.redeem("U9", code(ALEX, "a<b>c`d\u00a7e\nf"));
        assertEquals("a_b_c_d_e_f", links.playerName("U9"));
    }

    @Test
    void unreadableFileTurnsLinkingOffAndIsNeverChanged() throws Exception {
        for (String content : List.of("not: [valid", "- a list", "version: 2\nlinks: {}",
                "links: {}",
                "version: 1\nlinks:\n  U1:\n    uuid: not-a-uuid\n    name: Steve",
                "version: 1\nlinks:\n  U1:\n    uuid: " + STEVE + "\n    name: Bad Name!",
                "version: 1\nlinks:\n  lower:\n    uuid: " + STEVE + "\n    name: Steve",
                "version: 1\nlinks:\n  U1:\n    uuid: " + STEVE + "\n    name: A\n  U2:\n    uuid: " + STEVE + "\n    name: B")) {
            Files.writeString(file, content);
            AccountLinks broken = open();
            assertEquals(IssueOutcome.UNAVAILABLE, broken.issueCode(STEVE, "Steve").outcome(), content);
            assertEquals(RedeemOutcome.UNAVAILABLE, broken.redeem("U1", "ABCDEF").outcome());
            assertEquals(RemoveOutcome.UNAVAILABLE, broken.unlinkSlack("U1").outcome());
            assertEquals(RemoveOutcome.UNAVAILABLE, broken.unlinkPlayer(STEVE).outcome());
            broken.refreshName(STEVE, "Other");
            assertEquals(content, Files.readString(file));
            assertFalse(Files.exists(directory.resolve("links.yml.tmp")));
        }
    }

    @Test
    void binaryGarbageIsUnreadableToo() throws Exception {
        byte[] garbage = {(byte) 0xff, (byte) 0xfe, 0, 1, 2, (byte) 0x80};
        Files.write(file, garbage);
        assertEquals(IssueOutcome.UNAVAILABLE, open().issueCode(STEVE, "Steve").outcome());
        assertArrayEquals(garbage, Files.readAllBytes(file));
    }

    @Test
    void failedSaveLeavesTheLinkUnappliedAndTheOldFileInPlace() throws Exception {
        links.redeem("U1", code(STEVE, "Steve"));
        String before = Files.readString(file);
        // A directory in place of the temporary file makes the write fail.
        Files.createDirectory(directory.resolve("links.yml.tmp"));
        Redeemed result = links.redeem("U2", code(ALEX, "Alex"));
        assertEquals(RedeemOutcome.UNAVAILABLE, result.outcome());
        assertNull(links.issueCode(ALEX, "Alex").link());
        assertEquals(before, Files.readString(file));
        assertEquals(RemoveOutcome.UNAVAILABLE, links.unlinkSlack("U1").outcome());
        assertEquals("Steve", links.playerName("U1"));
        assertEquals("Steve", open().playerName("U1"));
    }

    @Test
    void leftoverTemporaryFileDoesNotBlockTheNextSave() throws Exception {
        Files.writeString(directory.resolve("links.yml.tmp"), "half written");
        assertEquals(RedeemOutcome.LINKED, links.redeem("U1", code(STEVE, "Steve")).outcome());
        assertEquals("Steve", open().playerName("U1"));
    }

    @Test
    void missingFileMeansNoLinks() {
        assertEquals(IssueOutcome.ISSUED, links.issueCode(STEVE, "Steve").outcome());
        assertNull(links.playerName("U1"));
        assertFalse(Files.exists(file));
    }
}
