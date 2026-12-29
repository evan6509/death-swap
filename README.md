# Death Swap

A server-side Fabric minigame for **Minecraft 26.2, 26.3, 26.4, or 26.4.1**
and **Java 25**. Build traps, swap locations, and try to be the last player alive.

For automatic fresh-seed rounds like Linked Hardcore, use the included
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

For development builds, use the JAR matching your exact server and client version.
Install one Death Swap JAR and the corresponding Fabric API in the server's `mods` folder.

| Minecraft | JAR suffix | Fabric API | Minimum Fabric Loader |
| --- | --- | --- | --- |
| 26.2 | `+mc26.2.jar` | `0.154.2+26.2` | `0.19.3` |
| 26.3 | `+mc26.3.jar` | `0.165.0+26.3` | `0.19.3` |
| 26.4 | `+mc26.4.jar` | `0.169.4+26.4` | `0.20.1` |
| 26.4.1 | `+mc26.4.1.jar` | `0.170.1+26.4.1` | `0.20.1` |

The published v1.0.0 downloads and Docker deployment remain on 26.2.
See [compatibility evidence](docs/COMPATIBILITY.md).

## Playing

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
while waiting. A successful swap clears pending portal travel from the old position.

The mod restores players it placed in spectator to survival when a match ends
or stops. Offline players recover on their next join. Recovery is recorded in
the world's `deathswap-spectators.txt`. The mod saves the group together and
keeps each record until the restored mode is verified in that player's saved
data. Matches themselves do not resume after a restart.

## Commands

In Docker mode, rounds start and rotate automatically. `/deathswap status` and
`/deathswapnetwork status` report gameplay and proxy progress; `/deathswap swap`
can force a location swap during an active, unpaused round. Start, except, stop, and
interval commands are for ordinary single-server mode. Change Docker timing in
`.env` and recreate the services with `./docker/compose.py up -d`.

| Command | Purpose | Permission |
| --- | --- | --- |
| `/deathswap` or `/deathswap status` | Show survivors, time remaining, and swaps | Everyone |
| `/deathswap start [players] [additional names...]` | Start with all eligible players, a selector, or listed online names | Operator level 2 |
| `/deathswap except <username>` | Start with all eligible players except the named online player | Operator level 2 |
| `/deathswap stop` | Cancel the match and restore spectators | Operator level 2 |
| `/deathswap swap` | Force a swap and reset the timer | Operator level 2 |
| `/deathswap interval <seconds>` | Set the next match's interval, 10–86400 seconds | Operator level 2 |

Stop the current match before changing its interval. The interval is held in
memory and resets to 300 seconds when the server restarts.

## Building and checking

Use a JDK 25 installation, as described in the [Fabric setup guide](https://docs.fabricmc.net/develop/getting-started/setting-up).
The repository includes the Gradle wrapper; a separate Gradle installation is
not required.

```sh
# Export JAVA_HOME pointing to your JDK 25 installation first.
# Build 26.2 first because its clean removes the entire build/ tree.
(
set -e
for target in 26.2 26.3 26.4 26.4.1; do
    export DEATHSWAP_MINECRAFT="$target"
    ./gradlew --no-daemon --max-workers=1 --project-cache-dir ".gradle/$target" clean build runGametest
    python3 scripts/verify_mod_jar.py
    python3 -m unittest discover -s scripts -p 'test_*.py' -v
done
python3 scripts/verify_proxy_jar.py
python3 docker/test_runtime.py
sh -n docker/entrypoint.sh
)
```

See [local validation results](docs/COMPATIBILITY.md#local-validation-2026-12-27).

The default local distributable is `build/libs/death-swap-1.0.0+mc26.2.jar`.
For a single target, set `DEATHSWAP_MINECRAFT` for both Gradle and JAR verification.
For example, `DEATHSWAP_MINECRAFT=26.4` selects Minecraft 26.4 and writes
`build/26.4/libs/death-swap-1.0.0+mc26.4.jar`. Each non-default target isolates
its GameTest world, reports, resources, and compiled classes under `build/TARGET/`.
Only the four exact versions above are accepted.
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
The release targets Minecraft **26.2**. The separate **26.3**, **26.4**, and
**26.4.1** builds on this branch are unreleased. The automated checks described above
do not establish connected-client play or a running Docker deployment.

Choose the appropriate artifact (where `VERSION` is the release version):

- `death-swap-VERSION+mc26.2.jar`: install in the Fabric server's `mods` folder
  alongside Fabric API. This Java 25 JAR is independent of the host OS/CPU;
  players need no client mod. Do not install a sources JAR.
- `death-swap-VERSION+mc26.3.jar`, `death-swap-VERSION+mc26.4.jar`, and
  `death-swap-VERSION+mc26.4.1.jar` are the standalone builds for the other
  Minecraft versions in the table above.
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
Published-release retries download the existing assets, compare the six build
deliverables byte for byte, and verify the published checksum manifest, notes,
JAR metadata, and ZIP contents. Verification failures leave the release unchanged
and fail the run; they do not silently accept matching asset names.
API failures stop the workflow rather than resetting numbering.

Main release runs hold one queue from version selection through publication
(using GitHub's `queue: max`, up to 100 waiting runs). Each checks out the exact
triggering SHA, builds and tests all four Minecraft targets with its selected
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
checking an overridden version. Packaging requires all four target builds and an
empty `build/release` directory. It stages four mod JARs, one shared proxy JAR,
and the existing 26.2 Docker source ZIP. Local validation does not
establish a successful GitHub Actions run, published release, connected-client
gameplay, or running Docker deployment.

License: MIT.
