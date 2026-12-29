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
        expected = {"name": "DeathSwap", "main": "com.deathswap.DeathSwapPlugin", "version": f"'{version}'"}
        for key, value in expected.items():
            values = [line.partition(":")[2].strip() for line in descriptor
                      if line and not line[0].isspace() and line.partition(":")[0].strip(" \"'") == key]
            if values != [value]:
                raise ValueError(f"Missing, duplicate or incorrect server plugin {key}: {path}")
        names = archive.namelist()
        if archive.testzip() or len(names) != len(set(names)) or not PRODUCTION_CLASSES <= set(names):
            raise ValueError(f"Invalid server plugin: {path}")
        for name in names:
            if name.endswith(".class"):
                check_class(name, archive.read(name))
    return [path]
