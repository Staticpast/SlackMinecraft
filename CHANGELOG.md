# Changelog

All notable changes to SlackMinecraft are in this file. The project uses [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [2.1.1] - 2026-12-31

* Updated the bundled Slack, WebSocket and I/O libraries.
* Fixed a possible conflict with other plugins that include the same annotation libraries.
* Requires Spigot or Paper for Minecraft 26.2 or later, and Java 25.

## [2.1.0] - 2026-12-13

* Added support for Minecraft 26.2 and later.
* Added account linking with `/slack link`. Slack messages from a linked player show their Minecraft name in game.
* Added `/slack unlink` in Minecraft and `!unlink` in Slack to remove a link.
* Added the `slackminecraft.link` permission. Every player has it by default.
* Changed the Minecraft command to `/slack`. `/smc` and `/slackminecraft` no longer work.
* Changed `!list` to show the number of players, and `!status` to show players, TPS and memory as separate values.
* Improved the default online, offline, advancement and command messages. An existing `config.yml` keeps its current messages.
* Improved join, quit, online and offline notices in Slack by making them smaller.
* Updated the bundled libraries.
* Fixed death messages repeating the player name.
* Requires Spigot or Paper for Minecraft 26.2 or later, and Java 25.

## [2.0.1] - 2026-09-06

* Improved message delivery when Slack limits how quickly the server can send messages.
* Fixed connection attempts continuing after the plugin shuts down.
* Fixed delayed messages being sent after shutdown begins.
* Requires Spigot or Paper for Minecraft 26.2, and Java 25.

## [2.0.0] - 2026-09-06

* Added support for Minecraft 26.2.
* Added Slack Socket Mode. An app-level token is now required with the bot token. Follow the [setup guide](https://github.com/Staticpast/SlackMinecraft/blob/v2.0.0/docs/setup.md) when upgrading from 1.x.
* Added `!list`, `!status` and `!tps` in Slack for player and server information.
* Added `/smc ignore add`, `/smc ignore remove` and `/smc ignore list` to keep a player's chat and events out of Slack. These need the `slackminecraft.admin` permission.
* Added support for a Slack channel ID in place of a channel name.
* Added limits on pending messages and retries. Messages can be dropped during a long Slack outage or rate limit.
* Changed command forwarding to send only the command name. Arguments stay private.
* Improved startup, Slack connection handling and shutdown.
* Improved incoming chat, user mentions and links.
* Fixed chat and commands cancelled by another plugin being sent to Slack.
* Fixed recipe unlocks being announced as advancements.
* Requires Spigot or Paper for Minecraft 26.2, and Java 25.

## [1.0.2] - 2020-01-13

* Added `options.echoCommands` to forward player commands to Slack. It is off by default.
* Added `i18n.commandExecuted` to change the text before a forwarded command.
* This version forwards the full command with its arguments. Leave forwarding off if arguments can contain private information.
* Made for Spigot 1.15.1 and Java 8. Not verified with current Minecraft servers or Slack.

## [1.0.1] - 2019-12-21

* Added `slack.icon` to choose the image on server notifications in Slack.
* Changed the default bot name from "Server" to "Minecraft".
* Changed the default connection notifications to "Online" and "Offline".
* Changed the default join and quit messages to italics.
* Made for Spigot 1.15.1 and Java 8. Not verified with current Minecraft servers or Slack.

## [1.0.0] - 2019-12-19

* Added chat between Minecraft and one Slack channel.
* Added player joins, quits, deaths and advancements in Slack.
* Added player names and avatars on messages in Slack.
* Added conversion of user mentions between Minecraft and Slack.
* Added settings for the bot name and server notification text.
* Made for Spigot 1.15.1 and Java 8. Not verified with current Minecraft servers or Slack.
