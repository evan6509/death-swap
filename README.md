# Death Swap

A server-side Fabric minigame for **Minecraft 26.2 or 26.3** and **Java 25**. Build traps,
swap locations, and try to be the last player alive.

Already running Linked Hardcore? See [Linked Hardcore modifier mode](#linked-hardcore-modifier-mode)
for the development build. Linked Hardcore handles transfers and world resets.

For a separate Death Swap network with automatic fresh-seed rounds, use the included
[Docker setup](docs/DOCKER.md): one proxy, two or more backend servers, and one
address for players. The first participant death ends the round and moves
everyone to a prepared fresh world. The vacated backend regenerates while the
group plays its next round. New rounds start automatically after the group
arrives and the start countdown finishes. Each fresh round starts with new
player data and inventory. The single-server instructions below retain the
ordinary elimination/last-survivor mode.

Install `death-swap-1.0.0+mc26.2.jar` from
[release v1.0.0](https://github.com/evan6509/death-swap/releases/tag/v1.0.0) and Fabric API `0.154.2+26.2` on a Fabric
server with Loader `0.19.3` or newer. Players can connect without installing
Death Swap on their clients. For a singleplayer/LAN world, install the mod and
Fabric API on the host. A match needs at least two players.

Development builds select an exact Minecraft target; use a matching server/client
version and Fabric API. Minecraft 26.3 uses Fabric API `0.165.0+26.3` and the
`+mc26.3.jar` artifact. The published v1.0.0 downloads above remain 26.2-only.
The Docker deployment remains on 26.2. See [compatibility evidence](docs/COMPATIBILITY.md).

## Linked Hardcore modifier mode

Use a build containing this integration. The v1.0.0 download predates it.

1. On both Linked Hardcore Fabric backends, install the matching Death Swap mod
   alongside the companion. For the 26.2 stack use Java 25, Fabric API
   0.156.0+26.2 and a companion exposing `isModifierActive`, `currentDeathGeneration` and
   `preparePlayerDeath`. Keep the Linked Hardcore Velocity plugin and reset
   executor. Leave the Death Swap proxy plugin and Docker supervisor out of
   this deployment. Selector-aware Manhunt, Shared Vitals and Death Swap JARs
   can all stay installed together. Only the selected modifier runs.
   For a 26.3 server with all three installed, use Fabric API 0.165.0+26.3
   and Loader 0.19.5 or newer to satisfy Shared Vitals.
2. Start with a fresh Linked Hardcore world on each backend. Remove any enabled
   Death Swap network configuration from this installation before boot.
   An enabled `config/deathswap/network.json` blocks Death Swap activation
   to prevent two controllers from driving one world.
3. Use `/linkedhardcore modifier deathswap` to select Death Swap and
   `/linkedhardcore modifier status` to check the current and pending choices.
   Linked Hardcore applies changes made during play to the next fresh run.
   With multiple modifiers installed the default is `none`. With only Death
   Swap installed it is selected by default. On older companions without a
   selector, Death Swap disables itself if either other modifier is present.
   While inactive it skips commands, timers, controller configuration, world
   state and spectator handling.
4. Optionally put
   `{"swapIntervalSeconds":300}` in `config/deathswap/linked.json` on both
   backends. The interval defaults to 300 seconds and accepts 10 through 86400.
   Keeping this file also makes a missing companion a startup error.
5. Check `/deathswap status` after joining. The countdown runs with at least two
   living survival players. Online players enter or leave the swap pool as
   eligibility changes. A disconnect pauses the clock only if fewer than two
   remain. Rejoining resumes participation without elimination. Operators can
   force a swap with `/deathswap swap`. Standalone lifecycle commands are absent.

Any player death closes the source, following Linked Hardcore's shared life
rule even before two players arrive. The companion reports the death. Death
Swap stops teleports and protects spectators through respawns, joins, and
proxy-initiated waits or transfers. It never declares a winner or resets a world.

The remaining clock is saved on orderly shutdown. A crash during play can
roll the clock back to its last save or the default full interval. A transfer
is saved immediately in the world's `deathswap-linked.json`. A restarted
source stays closed. The normal Linked Hardcore world reset removes this file
so the next generation starts fresh. A generation mismatch blocks startup.
Preserve the world and check the companion and proxy journals before recovery.

### Optional companion GameTests

With a matching local 26.2 companion JAR, run each scenario in a fresh
disposable fixture. The companion tests exercise server hooks without a live
proxy or connected clients. To include both other installed modifiers, add
`-PlinkedPeers=/path/to/manhunt.jar:/path/to/shared-vitals.jar` on Linux.
Use selector-aware builds matching the Minecraft target. For 26.3, set
`DEATHSWAP_MINECRAFT=26.3`, replace `-Pfabric_version=0.156.0+26.2` with
`-Ploader_version=0.19.5` and use the 26.3 companion and peer JARs.

```sh
./gradlew --no-daemon --max-workers=1 -Pfabric_version=0.156.0+26.2 -PlinkedCompanion=/path/to/fabric-mod-0.1.0.jar -PlinkedScenario=death runGametest
./gradlew --no-daemon --max-workers=1 -Pfabric_version=0.156.0+26.2 -PlinkedCompanion=/path/to/fabric-mod-0.1.0.jar -PlinkedScenario=transfer runGametest
./gradlew --no-daemon --max-workers=1 -Pfabric_version=0.156.0+26.2 -PlinkedCompanion=/path/to/fabric-mod-0.1.0.jar -PlinkedScenario=inactive runGametest
```

## Standalone play

Prepare a survival world and place players at their starting locations. The mod
uses their current locations and inventories; it does not reset the world,
spread players, refill health, or change gamerules or PvP settings.

1. Put participants in survival mode.
2. Optionally run `/deathswap interval 300` to choose the time between swaps.
3. Run `/deathswap start` to include every online, living survival player.
   Use `/deathswap start brxydxn1 Hotwheels1130` to pick players by name, or
   `/deathswap except username` to start with everyone eligible except that
   online player. Exclusion applies only to the match being started and does
   not change the excluded player's game mode. At least two participants must
   remain. Selectors such as `/deathswap start @a[gamemode=survival]` still work.
4. Build a trap before the next swap. A chat countdown announces the last ten
   seconds. The default interval is five minutes, measured in server ticks.
5. On each swap, everyone receives another surviving player's exact location
   and facing direction. With two players, their positions exchange. With more
   players, a shuffled cycle ensures everyone moves and each destination is
   used once. Swaps work across the Overworld, Nether, and End.

Death, disconnecting, or leaving survival mode eliminates a participant.
Eliminated players spectate until the match finishes; a dead player enters
spectator after respawning. The last remaining player wins. If every remaining
player dies in the same server tick, the match ends in a draw. Late joiners do
not enter an existing match, and eliminated players cannot rejoin it.

Players keep their own inventory, health, hunger, and effects when swapping.
Swaps wake sleeping players before capturing destination positions, dismount
players, reset movement and accumulated fall distance, and preserve dangerous
destinations. Teleport failure stops the match after
attempting to restore the players whose moves were attempted. A due swap waits
for dimension changes and End credits to finish. A forced swap reports failure
while waiting and remains due until the transfer completes. A successful swap clears pending portal travel from the old position.

The mod restores players it placed in spectator to survival when a match ends
or stops. Offline players recover on their next join. Recovery is recorded in
the world's `deathswap-spectators.txt`. The mod saves the group together and
keeps each record until the restored mode is verified in that player's saved
data. Matches themselves do not resume after a restart.

## Commands

In Docker mode, rounds start and rotate automatically. `/deathswap status` and
`/deathswapnetwork status` report gameplay and proxy progress; `/deathswap swap`
can force a location swap during an active, unpaused round. A failed managed
teleport pauses the round until an operator fixes the cause and runs
`/deathswap retry`. Start, except, stop, and
interval commands are for ordinary single-server mode. Change Docker timing in
`.env` and recreate the services with `./docker/compose.py up -d`.

| Command | Purpose | Permission |
| --- | --- | --- |
| `/deathswap` or `/deathswap status` | Show survivors, time remaining, and swaps | Everyone |
| `/deathswap start [players] [additional names...]` | Start with all eligible players, a selector, or listed online names | Operator level 2 |
| `/deathswap except <username>` | Start with all eligible players except the named online player | Operator level 2 |
| `/deathswap stop` | Cancel the match and restore spectators | Operator level 2 |
| `/deathswap swap` | Request a swap, deferred during dimension changes, and reset the timer on success | Operator level 2 |
| `/deathswap interval <seconds>` | Set the next match's interval, 10–86400 seconds | Operator level 2 |

Stop the current match before changing its interval. The interval is held in
memory and resets to 300 seconds when the server restarts.

## Building and checking

Use a JDK 25 installation, as described in the [Fabric setup guide](https://docs.fabricmc.net/develop/getting-started/setting-up).
The repository includes the Gradle wrapper; a separate Gradle installation is
not required.

```sh
# Export JAVA_HOME pointing to your JDK 25 installation first.
# Build sequentially in this order: default clean removes the entire build/ tree.
./gradlew --no-daemon --max-workers=1 --project-cache-dir .gradle/26.2 clean build runGametest
python3 scripts/verify_mod_jar.py
DEATHSWAP_MINECRAFT=26.3 ./gradlew --no-daemon --max-workers=1 --project-cache-dir .gradle/26.3 clean build runGametest
DEATHSWAP_MINECRAFT=26.3 python3 scripts/verify_mod_jar.py
python3 -m unittest discover -s scripts -p 'test_*.py' -v
python3 scripts/verify_proxy_jar.py
python3 docker/test_runtime.py
sh -n docker/entrypoint.sh
```

These are verification commands, not a record of a successful run.

The default local distributable is `build/libs/death-swap-1.0.0+mc26.2.jar`.
Setting `DEATHSWAP_MINECRAFT=26.3` selects the matching Minecraft/Fabric API
and writes `build/26.3/libs/death-swap-1.0.0+mc26.3.jar`, with its GameTest
world, reports, resources, and compiled classes isolated under `build/26.3`.
Every GameTest launch gets a fresh Loom run directory under `gametest/<UUID>`
or `linked-tests/<UUID>` in the selected build directory.
Only `26.2` and `26.3` are accepted. The default remains `26.2`.
Both artifacts declare their exact Minecraft version, Loader `>=0.19.3`,
and Java `>=25`; API floors are `>=0.154.2` and `>=0.165.0`, respectively.
Do not install the sources JAR. The build runs standalone match-rule and spectator-recovery
checks. GameTests exercise real server players over mock network connections,
including location snapshots, dimensions, inventories, timers, elimination,
recovery, managed-round arrivals, disconnect pauses, resets, restart handling,
and command permissions. The Velocity plugin has separate transfer/controller
tests; the Python suite checks the reset supervisor with disposable process and
filesystem fixtures. These checks do not establish human
multiplayer gameplay validation. The dedicated-server tests load the mod in
Fabric's server environment; the production JAR is also checked for accidental
client-class references and test code.

The proxy artifact is `velocity-plugin/build/libs/death-swap-proxy-1.0.0.jar`.
Docker builds and installs both artifacts plus the server/proxy dependencies.
Neither proxy deployment nor container startup is needed for ordinary mod use.

## Git workflow

`main` is the integration branch. `codex/development` is the long-lived working
branch, matching the user's other repositories. Routine development is committed
there and reviewed in a pull request into `main`. Merging requires approval.
A successful push to `main`, including a merged pull request, automatically
publishes a release. Development pushes, pull requests to `main`, and manual
workflow runs build, test, verify, and stage downloads without publishing.

## Releases and downloads

The current published release is [v1.0.0](https://github.com/evan6509/death-swap/releases/tag/v1.0.0),
published **2026-10-19** from commit `b3f3fa42fdd7949b5257ff81c1c8f1d08266f208`.
Its uploaded assets are:

- [death-swap-1.0.0+mc26.2.jar](https://github.com/evan6509/death-swap/releases/download/v1.0.0/death-swap-1.0.0%2Bmc26.2.jar)
- [death-swap-proxy-1.0.0.jar](https://github.com/evan6509/death-swap/releases/download/v1.0.0/death-swap-proxy-1.0.0.jar)
- [death-swap-docker-1.0.0+mc26.2.zip](https://github.com/evan6509/death-swap/releases/download/v1.0.0/death-swap-docker-1.0.0%2Bmc26.2.zip)
- [CHANGELOG.md](https://github.com/evan6509/death-swap/releases/download/v1.0.0/CHANGELOG.md)
- [SHA256SUMS](https://github.com/evan6509/death-swap/releases/download/v1.0.0/SHA256SUMS)

`codex/development` includes unreleased reset-replay timestamp and round-start
transfer-race fixes after that release. Its checked-in `mod_version` remains
`1.0.0`, so a local build's filename alone does not identify the published bytes.
The release targets Minecraft **26.2**. The current branch also builds a separate
**26.3** mod; it has not been published. The automated checks described above
do not establish connected-client play or a running Docker deployment.

Choose the appropriate artifact (where `VERSION` is the release version):

- `death-swap-VERSION+mc26.2.jar`: install in the Fabric server's `mods` folder
  alongside Fabric API. This Java 25 JAR is independent of the host OS/CPU;
  players need no client mod. Do not install a sources JAR.
- `death-swap-VERSION+mc26.3.jar`: matching mod for Minecraft 26.3 with Fabric
  API `0.165.0+26.3`. Install only the mod JAR matching your Minecraft version.
- Combined releases also include `death-swap-server.jar` for standalone Spigot,
  Paper, Purpur and Folia installations. The release version appears in
  `plugin.yml`. See the [server plugin guide](server-plugin/README.md).
- `death-swap-proxy-VERSION.jar`: matching Java 25 Velocity 4.0 controller for
  fresh-world networks. It requires the matching mod and reset supervisor;
  use the Docker bundle for the complete setup.
- `death-swap-docker-VERSION+mc26.2.zip`: source deployment bundle with Gradle
  wrapper, mod and proxy sources, Dockerfile, Compose helper, runtime supervisor,
  documentation, and `.env.example`. Extract, copy `.env.example` to `.env`,
  set a private forwarding secret and accept the EULA, then follow
  [docs/DOCKER.md](docs/DOCKER.md). Docker builds the matching version and fetches
  server dependencies; no container image is published. Use a host supporting
  the Java 25 base image, Docker Compose v2, and Python 3 for the host-side helper.
- `CHANGELOG.md` and `SHA256SUMS`: linked changes since the previous applicable
  stable release, installation requirements, source commit, and SHA-256 checksums.

The initial automatic release was `v1.0.0`. When no versions are reserved,
numbering starts at the checked-in `mod_version`. Each new
commit gets the next patch above all existing numeric `vMAJOR.MINOR.PATCH`
tags/releases, including drafts. Raising `mod_version` above that history starts
that requested version. Rerunning the same commit reuses its existing release
or unfinished tag/draft; published assets and tags are never overwritten.
Published-release retries download the existing assets, compare the staged build
deliverables byte for byte, and verify the published checksum manifest, notes,
JAR metadata, and ZIP contents. Verification failures leave the release unchanged
and fail the run; they do not silently accept matching asset names.
API failures stop the workflow rather than resetting numbering.

Main release runs hold one queue from version selection through publication
(using GitHub's `queue: max`, up to 100 waiting runs). Each checks out the exact
triggering SHA, builds and tests both Minecraft targets with its selected
version, creates an unpublished draft, uploads assets, downloads them again, checks their exact bytes, checksum
manifest, JAR metadata, and deployment ZIP contents, and then publishes. A failed
verification leaves the draft unpublished for inspection/retry. Older retries
cannot promote themselves over a newer stable release as Latest; only a release
of the current `main` tip can request Latest.

Actions must be enabled and repository policy must allow the release jobs'
`contents: write` permission. The built-in `GITHUB_TOKEN` is sufficient; no PAT,
signing key, or release secret is required. PR builds have read-only repository
permissions and do not depend on secrets. Branch protection should require the
`Build and test` job before merging. Local Gradle builds keep the checked-in
version unless `DEATHSWAP_VERSION` is set (for example,
`DEATHSWAP_VERSION=1.0.1 ./gradlew --no-daemon clean build runGametest`).

Release helper regression tests run with:

```sh
python3 -m unittest discover -s scripts -p 'test_*.py' -v
python3 -m unittest discover -s docker -p 'test_*.py' -v
python3 scripts/package_release.py
python3 scripts/verify_release_assets.py build/release
```

Use the same `DEATHSWAP_VERSION` for build, verification, and packaging when
checking an overridden version. Packaging requires both target builds and an
empty `build/release` directory. It stages both mod JARs, one shared proxy JAR, and the existing 26.2
Docker source ZIP; no 26.3 Docker bundle is declared. Local validation does not
establish a successful GitHub Actions run, published release, connected-client
gameplay, or running Docker deployment.

License: MIT.
