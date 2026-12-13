# Account linking

## Problem

Slack chat in Minecraft shows the Slack display name. Players know each other by their Minecraft names. Communities want a Slack user to appear under their Minecraft name.

## Users

- Players link their own Minecraft account to their own Slack account.
- Slack channel members post a code to prove they own the link.
- Server administrators install the plugin and keep the data file.

## Scope

- A player runs `/slack link`. The plugin replies only to that player with the text `!link CODE`. A click copies the text.
- A Slack user posts `!link CODE` in the connected channel. The plugin links the Slack user ID to the player UUID. It confirms in Slack and names the player.
- If the player is online, the plugin tells them which Slack user linked and how to undo it with `/slack unlink`.
- Linked Slack messages appear in Minecraft under the player's Minecraft name. Mentions of the Slack user in incoming messages use the same name.
- `/slack unlink` in game removes the link. `!unlink` in Slack removes the poster's own link.
- Unlinked users see no change.
- Minecraft to Slack does not change. It already uses the Minecraft name and skin.

## Rules

- A link does not stop impersonation. A Slack user without a link can still choose a display name that matches a player. Minecraft shows both in the same way.
- A link is display only. It grants no permission in Minecraft or Slack. It does not change the ignore list.
- One Slack user links to one player, and one player to one Slack user.
- A new link is refused when either side already has a link. The refusal tells the user to unlink first. The plugin never replaces a link silently.
- A code is made with `SecureRandom`. It has six characters from an alphabet without `0`, `1`, `I`, `L` and `O`.
- A code works once and expires after 10 minutes. A player has one active code. A new `/slack link` replaces the old code.
- The plugin keeps at most 256 pending codes in memory. When the limit is reached, the oldest code is dropped.
- A code is consumed on its first valid use, even when a link conflict then refuses the link. The check and the change run under one lock, so two users cannot use one code.
- A Slack user has five wrong codes in 10 minutes. After that the plugin ignores that user's attempts until the window ends. It posts one notice and then stays silent, so repeated attempts do not fill the outgoing queue. The plugin tracks at most 512 users.
- Pending codes and failed attempts are not saved. A restart clears them.
- Messages that start with `!link` or `!unlink` never go to Minecraft chat. This includes malformed messages and wrong codes.
- The plugin does not log codes.
- A successful link or unlink posts to the channel. Only the Slack user who posts the command sees errors and help. These replies use `chat.postEphemeral`, which needs no new scope.

## Commands and access

| Entry point | Behaviour | Access |
| --- | --- | --- |
| `/slack link` | Give the player a code. Refuse if the player is already linked. | `slackminecraft.link`, everyone by default. Players only. |
| `/slack unlink` | Remove the player's link. | `slackminecraft.link`, everyone by default. Players only. |
| Slack `!link CODE` | Use a code. | Members who can post in the configured channel. |
| Slack `!unlink` | Remove the poster's own link. | Members who can post in the configured channel. |

- `plugin.yml` sets no permission on `/slack`. Each sub-command checks its own permission.
- `ignore` still needs `slackminecraft.admin`. `IgnoreCommand` checks it before any other work.
- Tab completion lists only the sub-commands the sender may use.

## Data and access implications

- The plugin saves links in `plugins/SlackMinecraft/links.yml`. The file holds the Slack user ID, the player UUID and the last known player name for each link. It is separate from `config.yml`.
- The plugin writes the file to a temporary file in the same folder, flushes it, then replaces `links.yml` in one atomic move. A crash leaves the old file or the new file.
- A link change takes effect only after the file is written. If the write fails, the change is refused and the old state stays.
- If `links.yml` exists but is not valid, account linking is off. The plugin does not change or replace the file. It logs a warning. An administrator must fix or remove the file and restart. Any invalid entry, an unknown version or a duplicate UUID makes the whole file invalid. The plugin does not drop entries it cannot read, because the next write would lose them.
- The plugin refreshes the stored name when a linked player joins.
- Names are untrusted text. The plugin replaces characters other than letters, digits, `_`, `.` and `-` with `_` and cuts names to 32 characters. Slack names shown in game lose `§` and control characters.
- The Slack app manifest does not change. The feature uses the existing channel message events. It adds no scope, event or direct message.
- The code proves two things: the player ran `/slack link`, and the Slack user saw the code. The player decides where to post it. Anyone in the channel who posts a visible code first links to that player. The in-game notice names the Slack user and says how to undo the link.

## Threads

- Slack callbacks run `!link` and `!unlink`. They change links, write the file and queue replies. They do not call Bukkit.
- In-game notices run on the server thread through the Bukkit scheduler.
- `/slack` commands and the join listener run on the server thread.
- Readers use an immutable snapshot. All changes, pending codes and failed attempts are guarded by one lock.
- The file write is small and runs on the thread that makes the change. It can take a short time on a slow disk.

## Reasons for the design

- A code that the player starts in game means Slack users cannot choose a Minecraft name for themselves.
- Refusing a conflict is safer than replacing a link. A replaced link can take a name from another user without warning.
- A strict file check costs one restart after damage. A lenient check can lose links.
- Consuming a code on conflict keeps the rule simple. The player runs `/slack link` again.
- Separate permissions let players link without opening `ignore`.

## Outside the scope

- Direct messages, slash commands or new Slack scopes.
- Linking by admin command.
- Role, permission or ignore-list changes from a link.
- Several links for one user or player.
- Storing links in a database.

## Acceptance checks

These checks describe required observations. See [the live results](#live-results) for completed checks. They need a staging server that meets the [setup requirements](../setup.md#before-you-start) and a Slack app configured through that guide. Use test accounts.

1. As a player without operator status, run `/slack link`. Check that only that player sees the `!link CODE` text. Click it and check that it is on the clipboard.
2. Post `!link CODE` from a Slack test user. Check the Slack confirmation names the player. Check the player sees the Slack user and the `/slack unlink` hint.
3. Check that the `!link` message does not appear in Minecraft chat.
4. Send a Slack message from the linked user. Check it appears as `[Slack] <MinecraftName> text`. Mention the linked user from another account. Check it shows `@MinecraftName`.
5. Send a message from an unlinked Slack user. Check it is unchanged.
6. Reuse the same code. Check it is refused. Wait over 10 minutes with a new code. Check it is refused.
7. Post five wrong codes. Check one notice appears and later attempts get no reply.
8. Link a second Slack user to the same player. Check it is refused with an unlink instruction. Link the same Slack user to a second player. Check the same.
9. Restart the server. Check the link persists. Change the player's name if possible. Join and check the new name is used.
10. Stop the server. Damage `links.yml`. Start it. Check linking is off, the log has a warning and the file is unchanged. Restore the file.
11. Run `/slack unlink`. Check Slack chat returns to the Slack display name. Link again and post `!unlink` in Slack. Check the same.
12. As a player without `slackminecraft.admin`, run `/slack ignore list`. Check access is refused. Check tab completion shows `link` and `unlink` only.
13. Check that the Slack app needs no new scope or event.

### Live results

These checks ran on 2026-12-13 on Paper 26.4 with a real Slack workspace and one player, who was an operator. They used development builds of this feature.

| Behaviour | Result |
| --- | --- |
| A code from the game links the Slack user who posts it | Pass. |
| A linked user's Slack message shows the Minecraft name | Pass. |

All other acceptance checks remain unverified.

## Open questions

- Whether to post a Slack notice when a player unlinks in game.
- Whether a failed-attempt limit should also apply per player.

## Status

- The feature exists in the development code with automated tests.
- Some live acceptance checks pass. See [the live results](#live-results).
- This document does not establish a deployment or public release.
