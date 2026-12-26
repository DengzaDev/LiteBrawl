# AGENTS.md

LiteBrawl — small-scale brawl minigame plugin for Paper 1.21.1 / Java 21. Single-module Maven project (current `1.1.6-Release`). Authoritative docs: `README.md` (Chinese) and `docs/`.

## Setup commands

- Build + test: `mvn -B package` (compiles, runs tests, shades `target/LiteBrawl-<version>-Release.jar` + release hotfix)
- Unit tests: `mvn -B test` (no server needed)
- CI mirror: `mvn -B -ntp verify` (what `.github/workflows/build.yml` runs on push/PR)
- Web console check: `node tools/WebCheck.cjs` (inline JS syntax + YAML highlighter in `web/index.html`)
- Offline smoke scripts live in `tools/` (`YamlSmoke.java`, `StorageCheck.java`, `ChatFormatCheck.java`, `DbSeed.java`, …) — run with JDK 21 and Maven deps on the classpath.
- No formatter/linter is configured — match surrounding code.

## Project layout

- `src/main/java/com/litebrawl/` — feature-grouped packages: `game/`, `combat/`, `data/` (SQLite/MySQL, `Profile`), `map/`, `npc/`, `bot/`, `shop/`, `cosmetic/`, `team/`, `duel/`, `room/`, `progress/`, `replay/`, `boost/`, `board/` `display/` `scoreboard/` `ui/`, `chat/`, `filter/`, `hotfix/`, `extension/` + `api/` (public events for extensions), `compat/` (LuckPerms/AuthMe/Grim/NoCheatPlus + platform scheduler), `web/` (built-in HTTP(S) console), `backup/`, `integration/`, `listener/`, `rules/`, `settings/`, `vote/`, `proxy/`, `config/`, `util/`.
- `LiteBrawlPlugin.java` wires lifecycle / reload; `Settings.java` is the typed configuration reader.
- `src/main/resources/` — `plugin.yml`, `config.yml`, `messages.yml`, `shop.yml`, `cosmetics.yml`, `cosmetics-shop.yml`, `features.yml`, `banned-words.txt`, `web/index.html`.
- `src/test/java/com/litebrawl/` — 39 JUnit 5 tests mirroring main packages (pure-logic only).
- `docs/` — design/extension notes (`EXTENSION_DEVELOPMENT.md`, `hotfix-restore.md`, `i18n-merge-1.1.0.md`, …); `tools/` — offline checks (not packaged); `assets/` — icon/preview images.

## Code style

- 4-space indent, UTF-8, standard Java brace style; `PascalCase` classes, `camelCase` methods/fields, `UPPER_SNAKE_CASE` constants.
- Player-visible text: Chinese MiniMessage (`<gold>`), never legacy `§` color codes.
- New config keys: Chinese comment in `config.yml`, read only through `Settings.java`; missing keys must fall back to code defaults (backward compatibility).
- New behavior goes in the existing feature package; keep wiring in `LiteBrawlPlugin` / `Settings`.
- `SqlStorage.COLUMNS` and bound-parameter order must stay identical; never do DB I/O on the main thread (async scheduler).
- `com.litebrawl.api.event.*` and `com.litebrawl.extension.*` are public extension contracts — avoid breaking changes (see `docs/EXTENSION_DEVELOPMENT.md`).

## Testing instructions

- JUnit Jupiter 5 (surefire). Test classes `<Feature>Test`; `@DisplayName` encouraged; no coverage gate.
- Cover runtime-independent logic: serialization, validation, path handling, config parsing/merging, period keys, platform scheduler abstractions.
- Bukkit/Paper runtime behavior (GUI, events, entities, commands) cannot be unit-tested here — note manual verification steps and test on a Paper 1.21.1 server when possible.
- Before submitting: `mvn -B test` and `mvn -B package` must pass; CI runs `mvn -B -ntp verify`.

## PR & commit conventions

- Commit subjects: concise Chinese, usually prefixed `修复` / `新增` / `发布` or a scope like `docs/` (e.g. `修复 /maps select 不传送玩家`).
- PRs follow `.github/PULL_REQUEST_TEMPLATE.md`; explain what & why, list concrete verification, note effects on config / player data / commands / permissions / `/api/*`.
- Include screenshots for UI changes; manual-test details for server-runtime changes.

## Local dev & data safety

- Integration testing uses a local Paper 1.21.1 server (`test-server/`, gitignored). After replacing a jar with the same filename, delete `plugins/.paper-remapped/<jar>` or Paper reuses stale remapped classes.
- `/litebrawl reload` reloads most settings; changing `storage.type` requires restart; `/api/reload` restarts the web listener (e.g. after cert changes).
- Never commit `target/`, `test-server/`, `*.zip` (e.g. `test-server.zip`), `*.db`, `*.jar`, `hs_err_pid*.log`, `replay_pid*.log`, `.worktrees/`, `.tmp-*`, certificates/`web.p12`, or files containing `web.token` / real credentials.
- Web console: token in `web.token`; HTTPS via `web.ssl.*`; Host must match `web.allowed-hosts` when accessed by domain.
- Requires JDK 21 (`JAVA_HOME`). If `mvn` hangs verifying remote repo metadata, use `mvn -o` (offline) once deps are cached.
