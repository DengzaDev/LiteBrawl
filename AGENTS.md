# Repository Guidelines

## Project Structure & Module Organization

LiteBrawl is a single-module Maven plugin targeting Paper 1.21.1 and Java 21.

- `src/main/java/com/litebrawl/`: Feature-grouped Java sources (`game/`, `combat/`, `data/`, `map/`, `web/`). `LiteBrawlPlugin` handles lifecycle wiring; `Settings` is the typed view of configuration.
- `src/main/resources/`: `plugin.yml`, `config.yml`, `messages.yml`, `web/index.html`, and runtime resources.
- `src/test/java/com/litebrawl/`: JUnit tests mirroring main package names.
- `tools/`: optional offline checks such as `WebCheck.cjs`, `YamlSmoke.java`, and `StorageCheck.java`. `assets/` holds static material; `docs/` contains supporting notes.

## Build, Test, and Local Development

```bash
mvn -B test       # Run unit tests without a server
mvn -B package    # Compile, test, and shade target/LiteBrawl-<version>-Release.jar
mvn -B verify     # Mirror the CI build
node tools/WebCheck.cjs
```

For integration tests, install the built jar into a local Paper 1.21.1 server under `plugins/`. After rebuilding the same filename, clear `plugins/.paper-remapped/` so Paper does not reuse a stale remap cache. `/litebrawl reload` reloads most settings; changing `storage.type` requires a restart.

## Coding Style & Naming Conventions

Use four-space indentation, UTF-8, and standard Java brace style. Prefer `PascalCase` classes, `camelCase` methods/variables, and `UPPER_SNAKE_CASE` constants. Add new behavior under the existing feature package. No formatter/linter is configured; match surrounding code and keep changes focused.

Use Chinese, player-visible MiniMessage text such as `<gold>`; do not use legacy `§` color codes. Add Chinese comments to new configuration keys and read them through `Settings`, never directly in feature code.

## Testing Guidelines

Tests use JUnit Jupiter 5. Name classes `<Feature>Test` and use descriptive test-method names; `@DisplayName` is encouraged. There is no coverage threshold. Cover runtime-independent logic: serialization, validation, and path handling. Document manual verification on Paper for Bukkit GUI, event, or entity changes. Run `mvn -B test`, and ensure `mvn -B package` passes before submitting.

## Commit & Pull Request Guidelines

No strict commit format is enforced. Recent history favors concise Chinese subjects stating the change and intent, often prefixed with `修复`, `新增`, or a scope such as `docs/`.

PRs should explain what and why, identify the change type, and list concrete verification steps. Note effects on configuration, player data, commands/permissions, or `/api/*`. Include screenshots for UI changes and manual-test details for server-runtime changes.

## Configuration & Data Safety

Preserve backward compatibility: missing new configuration keys must fall back to code defaults. Keep `SqlStorage.COLUMNS` and bound-parameter ordering synchronized, and avoid database I/O on the main thread. Never commit `target/`, `test-server/`, databases, certificates, or files containing `web.token` or real credentials.
