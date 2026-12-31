"""Validate the server edition when preparing or checking a combined release."""
import os
from pathlib import Path
from zipfile import ZipFile

FILENAME = "death-swap-server.jar"


def server_assets(directory, version):
    # Standalone Fabric packaging and historical releases use the original set.
    if os.environ.get("INCLUDE_SERVER_PLUGIN") != "true":
        return []
    path = Path(directory) / FILENAME
    if path.is_symlink() or not path.is_file():
        raise ValueError(f"Missing server plugin {path}")
    with ZipFile(path) as archive:
        names = archive.namelist()
        required = {"plugin.yml", "com/deathswap/DeathSwapPlugin.class", "com/deathswap/RegionPlatform.class"}
        if archive.testzip() or len(names) != len(set(names)) or not required.issubset(names):
            raise ValueError(f"Incomplete or corrupt server plugin {path}")
        descriptor = archive.read("plugin.yml").decode().splitlines()
        for key, expected in (("name", "DeathSwap"), ("main", "com.deathswap.DeathSwapPlugin"),
                              ("version", f"'{version}'"), ("folia-supported", "true")):
            if [line for line in descriptor if line.startswith(key + ":")] != [f"{key}: {expected}"]:
                raise ValueError(f"Incorrect server plugin {key} in {path}")
        for name in names:
            if name.endswith(".class"):
                data = archive.read(name)
                if (data[:8] != bytes.fromhex("cafebabe00000045") or not name.startswith("com/deathswap/")
                        or name[:-6].encode() not in data):
                    raise ValueError(f"Invalid Java 25 class {name}")
    return [path]
