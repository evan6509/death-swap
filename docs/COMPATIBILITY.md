# Minecraft compatibility

Death Swap builds a separate Java 25 Fabric JAR for each exact Minecraft
release in this table. Set `DEATHSWAP_MINECRAFT` for both Gradle and the JAR
verifier. The default is 26.2. Unlisted targets fail configuration.

| Minecraft | Fabric API | Minimum Loader | Output |
| --- | --- | --- | --- |
| 26.2 | `0.154.2+26.2` | `0.19.3` | `build/libs/death-swap-VERSION+mc26.2.jar` |
| 26.3 | `0.165.0+26.3` | `0.19.3` | `build/26.3/libs/death-swap-VERSION+mc26.3.jar` |
| 26.4 | `0.169.4+26.4` | `0.20.1` | `build/26.4/libs/death-swap-VERSION+mc26.4.jar` |
| 26.4.1 | `0.170.1+26.4.1` | `0.20.1` | `build/26.4.1/libs/death-swap-VERSION+mc26.4.1.jar` |

Each JAR requires Java `>=25`, its exact Minecraft release and at least the
numeric Fabric API version listed above. Use matching server and client versions.
Follow the [README build commands](../README.md#building-and-checking).
The shared proxy project has one output directory, so the builds run
sequentially with separate Gradle project caches. Build 26.2 first because its
`clean` removes `build/`. Other targets isolate compiled classes, resources,
JARs, GameTest worlds and reports under `build/TARGET/`.

## Minecraft 26.4 and 26.4.1 (2026-12-27)

Mojang's [version manifest](https://piston-meta.mojang.com/mc/game/version_manifest_v2.json)
lists both versions as releases. Each version document specifies Java 25.
The downloaded version documents and Loom's server and client JARs matched
the published SHA-1 values. The server checksums are recorded below.

| Mojang metadata | Server SHA-1 |
| --- | --- |
| [26.4](https://piston-meta.mojang.com/v1/packages/939140a66838424aa7b3e2e2457bdfba2577f29c/26.4.json) | `61082a6d523bb729ae1e775a0c3c74bdee576c27` |
| [26.4.1](https://piston-meta.mojang.com/v1/packages/2e78ccd27d8b41f8450ba452a9d47689ee544578/26.4.1.json) | `20079a472e74225dc17f924ae69eb7710b372f58` |

Fabric Meta lists stable Loader 0.20.1 for
[26.4](https://meta.fabricmc.net/v2/versions/loader/26.4) and
[26.4.1](https://meta.fabricmc.net/v2/versions/loader/26.4.1).
The [Fabric API Maven index](https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/maven-metadata.xml),
POMs and embedded `fabric.mod.json` files agree on the API versions. Both API
JARs declare Minecraft `~26.4-`, Loader `>=0.20.0` and Java `>=25`. Death Swap
requires the tested stable Loader 0.20.1 on these targets. The Gradle-resolved
artifacts matched the Maven downloads.

| Fabric API POM | API JAR SHA-256 |
| --- | --- |
| [0.169.4+26.4](https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/0.169.4+26.4/fabric-api-0.169.4+26.4.pom) | `789eaeb483dc47eb26946550e3df675c44051d92f7c5d1658a585e9c5fcc29a7` |
| [0.170.1+26.4.1](https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/0.170.1+26.4.1/fabric-api-0.170.1+26.4.1.pom) | `f12968c58ba86ada3840f3cab59db7e695974498b7aa85f7b8c759201a1f977b` |

Loom 1.17.14 failed during Minecraft setup when parsing Mojang's LWJGL
version suffix. [Loom 1.20.2](https://maven.fabricmc.net/net/fabricmc/fabric-loom/1.20.2/fabric-loom-1.20.2.module)
handles the suffix and requires Gradle 9.9 or newer. The wrapper pins Gradle
9.9.4 and its distribution SHA-256.

Minecraft 26.4 separates command parsing from suggestions. The new
`src/mc26.4/` adapter uses Minecraft's serializable string and integer
arguments and `SuggestionProviders.serverOnly` for player names. Its
GameTest adapter uses the server's `parseBox()` and `suggestionBox()`.
Minecraft 26.2 and 26.3 share `src/mc26.2/` and the original dispatcher API.
All targets use Minecraft's permission check for `COMMANDS_GAMEMASTER`.
Match rules, player selection, teleportation, recovery and network logic
remain shared. Tests cover operator command tree delivery to a mock connection,
interval bounds and completion of the last name in a list.

## Release and deployment scope

CI builds and verifies all four targets sequentially. Release staging requires
the four mod JARs, the shared Velocity plugin, and the original
`death-swap-docker-VERSION+mc26.2.zip`. Publication checks cover the complete
asset set, exact JAR metadata, checksums and downloaded bytes. The release
regression tests simulate GitHub operations.

Docker, FabricProxy-Lite and the deployment instructions remain on 26.2.
The deployment source ZIP includes the command adapters needed to rebuild the
mod. The published v1.0.0 release only supports 26.2.

## Local validation (2026-12-27)

Clean builds with JDK 25.0.5.1, Gradle 9.9.4 and Loom 1.20.2 passed for all
four targets in the order listed above. Gradle used two workers, separate
project caches and disposable GameTest directories configured for
`127.0.0.1` and port `0`. Each directory retained `eula=false`.
The build also rejected a `26.4.1-rc-4` selection.

Each target passed 3,547 rule and recovery checks, 30 server GameTests
(29 Death Swap tests and Minecraft's `always_pass`), 16 Velocity tests,
the production mod JAR verifier and 43 release-helper tests. The GameTest
reports contained the same test names and no failures, errors or skips.
The shared proxy verifier, 29 Docker runtime tests, four capacity tests
and entrypoint shell syntax check passed. All reset tests used disposable
fixtures. Connected-client gameplay, live deployment and GitHub Actions
were outside this local run.

## Earlier Minecraft 26.3 inspection (2026-10-24)

The official [Minecraft manifest](https://piston-meta.mojang.com/mc/game/version_manifest_v2.json)
lists 26.3 as a release. Its [version metadata](https://piston-meta.mojang.com/v1/packages/61fff1316bd50312624a858bbb5eb18fa45208ed/26.3.json)
specifies Java 25 and server SHA-1
`33680f5f2ac32864d6d7cf5e56a705fdb3e05f4c`; the server used by Loom matches.

Fabric's [Maven metadata](https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/maven-metadata.xml)
lists stable `0.165.0+26.3`. Its [POM](https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/0.165.0+26.3/fabric-api-0.165.0+26.3.pom)
and downloaded JAR agree on that version. The JAR's `fabric.mod.json` declares
Minecraft `~26.3-`, Loader `>=0.19.3`, and Java `>=25`. The command, entity-event,
lifecycle, and networking modules' embedded constraints were also inspected.
Downloaded API JAR SHA-256:
`18442e2ad466d6ef41c37dbb4cb68495e6ca6658b1f1ee9be76143d155ef2c88`.

The actual mapped 26.3 classes were inspected with `javap`, including
`ServerPlayer.teleportTo(ServerLevel, double, double, double, Set<Relative>, float, float, boolean)`,
`ServerPlayer.level()`, `setGameMode(GameType)`, `Entity.stopRiding()`,
`resetFallDistance()`, `setDeltaMovement(Vec3)`, `PlayerList.respawn(...)`,
`CommonListenerCookie.createInitial(...)`, and GameTest mock-player methods.
The original shared source compiled against 26.3 without adapters. Server
GameTests exercise those calls and Fabric event registration; a dependency
version change alone is not the compatibility evidence.

## Earlier 26.2 and 26.3 validation (2026-10-24)

With exported `JAVA_HOME` pointing to JDK 25.0.5+8, both targets passed
`./gradlew --no-daemon --max-workers=1 --project-cache-dir .gradle/TARGET clean build runGametest`,
using `DEATHSWAP_MINECRAFT=26.3` for 26.3. The local run built 26.3 first,
preserved its completed output outside `build/` during the 26.2 clean build,
then restored it for combined packaging. CI uses the documented 26.2-first order.

| Evidence | 26.2 | 26.3 |
| --- | --- | --- |
| Clean Gradle build | Passed | Passed |
| Standalone rule/recovery checks | 3,547 passed | 3,547 passed |
| Automated server GameTests | 29 passed, zero failures/errors | 29 passed, zero failures/errors |
| Death Swap tests within that total | 28 (plus one Minecraft baseline) | 28 (plus one Minecraft baseline) |
| Proxy JUnit tests | 16 passed | 16 passed |
| Production JAR verification | Passed | Passed |
| GameTest EULA file | `eula=false` | `eula=false` |

`python3 -m unittest discover -s scripts -p 'test_*.py' -v` passed all 41 tests
under each target's `DEATHSWAP_MINECRAFT` selection.
New target/packaging tests first failed against the original implementation;
release-publication tests also failed with four deliverables before the notes
writer was updated. These checks now pass, including corrupt/missing 26.3 asset
rejection on simulated publication retries.

`python3 scripts/verify_proxy_jar.py`, `python3 docker/test_runtime.py`
(29 disposable-fixture tests), and `sh -n docker/entrypoint.sh` passed.
Local `package_release.py` and `verify_release_assets.py build/release` passed
for all four deliverables. No release, tag, or PR was created. No live server
or world was touched. No connected-client session, container deployment, or
successful GitHub Actions run is claimed by this local evidence.
