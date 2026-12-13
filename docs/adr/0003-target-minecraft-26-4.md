# Target Minecraft 26.4 and Java 25

- Date: 2026-12-13.
- Status: accepted.
- Supersedes: [ADR 0001](0001-target-minecraft-26-2.md).

## Context

The maintainer requests a build against the Minecraft 26.4 server API. The plugin compiles against that API without source changes.

## Decision

- Compile against the Spigot 26.4 API with Java 25. Paper servers provide the same API.
- Keep the Spigot API in Maven's `provided` scope.
- Set `plugin.yml` to API version `26.4`.
- Keep Paper-only TPS access optional. Return an unavailable result on servers without that API.
- Build one JAR for the current Spigot/Paper target.

## Consequences

- The build and server require Java 25.
- Servers older than 26.4 refuse to load this build. They can stay on release 2.0.1, which targets 26.2.
- Folia is not supported.
- Any expansion of the supported platforms needs a separate decision and validation.

See [architecture.md](../architecture.md) for the current runtime design.
