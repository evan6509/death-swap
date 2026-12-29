#!/usr/bin/env python3
"""Check the installable Fabric JAR, including target, version, and server code."""
import json
import os
from pathlib import Path
import sys
from typing import NamedTuple
import zipfile

from classfile import check_class
from release_version import parse_version, properties


class FabricTarget(NamedTuple):
    api: str
    loader: str


# Check the built metadata independently of Gradle's selected properties.
TARGETS = {
    "26.2": FabricTarget("0.154.2", "0.19.3"),
    "26.3": FabricTarget("0.165.0", "0.19.3"),
    "26.4": FabricTarget("0.169.4", "0.20.1"),
    "26.4.1": FabricTarget("0.170.1", "0.20.1"),
}


def mod_directory(minecraft):
    return Path("build/libs") if minecraft == "26.2" else Path("build") / minecraft / "libs"


PRODUCTION_CLASSES = {f"com/deathswap/{name}.class" for name in """
    DeathSwapCommands DeathSwapGame DeathSwapMod MatchRules NetworkConfig NetworkFiles
    NetworkRoundCoordinator NetworkRoundCoordinator$Hold PlayerSwapper PlayerSwapper$Location
    SpectatorRecovery CommandArguments
""".split()}


def verify(directory=None, version=None, minecraft=None):
    props = properties()
    minecraft = minecraft or os.environ.get("DEATHSWAP_MINECRAFT", props["minecraft_version"])
    if minecraft not in TARGETS:
        raise ValueError(f"Unsupported Minecraft target: {minecraft}")
    if directory is None:
        directory = mod_directory(minecraft)
    version = version or os.environ.get("DEATHSWAP_VERSION", props["mod_version"])
    parse_version(version)
    expected = f"{version}+mc{minecraft}"
    jar = Path(directory) / f"death-swap-{expected}.jar"
    if not jar.is_file() or not jar.stat().st_size:
        raise ValueError(f"Missing or empty distributable: {jar}")
    with zipfile.ZipFile(jar) as archive:
        names = archive.namelist()
        if archive.testzip() or len(names) != len(set(names)):
            raise ValueError("Corrupt or duplicate JAR entries")
        metadata = json.loads(archive.read("fabric.mod.json"))
        if (metadata["id"] != "deathswap" or metadata["version"] != expected
                or metadata["depends"]["minecraft"] != minecraft
                or metadata["depends"].get("fabricloader") != ">=" + TARGETS[minecraft].loader
                or metadata["depends"].get("fabric-api") != ">=" + TARGETS[minecraft].api
                or metadata["depends"]["java"] != ">=25"
                or metadata["entrypoints"]["main"] != ["com.deathswap.DeathSwapMod"]):
            raise ValueError("Incorrect Fabric identity, embedded version, entrypoint, or target")
        required = {"LICENSE"} | PRODUCTION_CLASSES
        if not required <= set(names) or any(not archive.read(name) for name in required):
            raise ValueError("Missing or empty production files")
        for name in names:
            if name.endswith(("Test.class", "Tests.class")) or name.startswith("com/deathswap/TestCommands"):
                raise ValueError("Test code leaked into mod")
            if name.endswith(".class"):
                data = archive.read(name)
                check_class(name, data)
                if b"net/minecraft/client/" in data:
                    raise ValueError("Client classes in server mod")
    return jar, metadata


if __name__ == "__main__":
    jar, _ = verify(sys.argv[1] if len(sys.argv) > 1 else None)
    print(f"Verified {jar.name}: metadata, Java 25, server-only code, and production classes.")
