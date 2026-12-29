"""Validate the server edition when preparing or checking a combined release."""
import os
from pathlib import Path
from zipfile import ZipFile

from classfile import check_class

PRODUCTION_CLASSES = {f"com/deathswap/{name}.class" for name in """
    DeathSwapPlugin Game Game$Candidate Game$Start MatchRules Platform RegionPlatform
    SpectatorRecovery Spectators Swap Swap$Result
""".split()}

FILENAME = "death-swap-server.jar"


def server_assets(directory, version):
    # Standalone Fabric packaging and historical releases use the original set.
    if os.environ.get("INCLUDE_SERVER_PLUGIN") != "true":
        return []
    path = Path(directory) / FILENAME
    if path.is_symlink() or not path.is_file():
        raise ValueError(f"Missing server plugin {path}")
    with ZipFile(path) as archive:
        descriptor = archive.read("plugin.yml").decode().splitlines()
        names = archive.namelist()
        if (archive.testzip() or len(names) != len(set(names)) or "name: DeathSwap" not in descriptor
                or "main: com.deathswap.DeathSwapPlugin" not in descriptor
                or f"version: '{version}'" not in descriptor or not PRODUCTION_CLASSES <= set(names)):
            raise ValueError(f"Invalid server plugin or version: {path}")
        for name in names:
            if name.endswith(".class"):
                check_class(name, archive.read(name))
    return [path]
