# Death Swap server plugin

One Java 25 JAR runs the standalone last-survivor game on Spigot, Paper, Purpur
and Folia for Minecraft 26.2 and 26.3. Clients can join without a mod. The
plugin uses the existing world, inventories, health, hunger, effects, gamerules
and PvP settings. Prepare a survival world and starting positions before play.

## Build and install

From the repository root with a Java 25 JDK, run

```sh
./gradlew --no-daemon --max-workers=1 -p server-plugin build
```

Copy `server-plugin/build/libs/death-swap-server-1.0.0.jar` to the stopped
server's `plugins/` directory and start the server. Install one copy. No Fabric
or proxy dependencies are required. The plugin has its own Gradle settings and
uses the repository wrapper and the shared Java match rules and spectator
journal. The root Fabric build, Docker deployment, Velocity plugin, Linked
Hardcore integration all run separately. Combined releases include
`death-swap-server.jar` with the selected release version in `plugin.yml`.
Set `DEATHSWAP_VERSION` to override the default local version. This plugin
does not manage proxy transfers, fresh worlds or linked lives.

## Play

Everyone can check status. The remaining commands require `deathswap.admin`
(defaults to operators).

| Command | Effect |
| --- | --- |
| `/deathswap` or `/deathswap status` | List survivors, remaining seconds and successful swaps. |
| `/deathswap start` | Start with all online, living survival players. |
| `/deathswap start Alex Steve` | Select distinct online players by name. |
| `/deathswap except Alex` | Start with all eligible players except Alex for this round. |
| `/deathswap interval 300` | Set 10–86400 seconds between swaps while idle. The default resets to 300 on restart. |
| `/deathswap swap` | Force a swap and reset the timer on success. |
| `/deathswap retry Alex` | Retry a rejected position return for an online player after movement settles. |
| `/deathswap stop` | Cancel the match and restore spectators. |

Start also recognizes `@s`, `@a` and the leading selector
`@a[gamemode=survival]`. Other vanilla selector expressions are unsupported.
Start requires at least two eligible players. Late joiners stay outside the
match. The countdown uses 20 server ticks per second and announces the last
ten seconds. Each swap wakes sleepers, snapshots positions and facing, and
moves survivors in a shuffled cycle across worlds. Players dismount and lose
velocity and fall distance. Dangerous destinations are intentional.

Death, quitting or leaving survival eliminates a participant. Eliminated
players spectate after respawning or reconnecting. The last survivor wins.
The game waits an extra global tick before announcing a winner so concurrent
deaths and quits can draw. Folia regions have independent clocks.

## Recovery and threading

Spigot runs on the primary thread. Paper, Purpur and Folia use a global clock
for match state, entity tasks for player reads and writes, and a destination
region task to check ownership and chunk availability. All snapshots and
checks finish before any asynchronous teleports start. Movement resets follow
the player to the new owner. No scheduler blocks on a teleport future.
A death after an accepted teleport counts as an elimination even if the next
owner task has yet to run. Dead players skip movement cleanup. Invalid
snapshots retry every five ticks within the same 600-tick deadline.

A failed swap stops play and attempts to return participants to their own
snapshots. This is best effort. Other plugins can cancel teleports, and
players can move, take damage or die between regional ticks. The server
cannot make several teleports atomic. After 600 ticks, settled moves can
roll back while slow ones await completion. A disconnect releases that
session. Pending returns retry on rejoin or respawn, and unresolved players
cannot start another match. Status shows pending and in-flight counts. The
plugin reserves room for all selected players before starting, with a limit
of 4,096 outstanding returns. An unresolved move must settle or the session
must end before another return is attempted. Position recovery is in memory only. Stop the
match and let any swaps finish before shutting down.

Keep `plugins/DeathSwap/spectators.txt` with the server. The plugin records
UUIDs before changing mode and saves restored player data before removing
records. Regional servers batch writes on a single background queue and
recheck the session and desired mode on the owner thread. Offline or dead players recover on join or respawn. A cancelled
mode restoration retries every 100 ticks. During disable, players outside the
current region's ownership recover on the next join. Matches do not resume
after a restart.

## Verification

The build compiles common code against Spigot 26.2 and the optional regional
adapter against Folia 26.2. It runs the packaged JAR against each API in a
separate JVM and checks the plugin descriptor, Java 25 bytecode, and API
method and field references. The tested API coordinates use these versions.

| Platform | 26.2 | 26.3 |
| --- | --- | --- |
| Spigot | 26.2-R0.1-SNAPSHOT | 26.3-R0.1-SNAPSHOT |
| Paper | 26.2.build.135-stable | 26.3.build.278-stable |
| Purpur | 26.2.build.2633-stable | 26.3.build.2662-stable |
| Folia | 26.2.build.7-beta | 26.3.build.31-stable |

The Spigot loader tests load the JAR through each API's JavaPluginLoader
with a mocked server. The Folia tests compile the global, region and entity
scheduler implementations from the matching development bundles. They drive
the schedulers with simulated world queues, entity handles, players and
teleport results on separate threads. Coverage includes ownership changes,
retirement before and after submission, rejected and cancelled moves,
late completion, quit mid-swap, rollback and deferred spectator restoration.
Test sources and server APIs are excluded from the JAR.

These checks do not exercise live server implementations of teleports,
connected clients, other plugins or production player data. Before a live
rollout, test a disposable server with two clients in different worlds and a
third spectator. Check successful swaps, a cancelled teleport, simultaneous
eliminations, reconnect during a swap, and stop/restart recovery.
