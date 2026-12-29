"""Validate the server edition when preparing or checking a combined release."""
import os
import re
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
        # The checked-in descriptor uses plain top-level keys. Reject other
        # YAML key forms so escapes, aliases and merges cannot redefine them.
        fields = {}
        for line in descriptor:
            if not line or line[0].isspace() or line.startswith("#"):
                continue
            key, separator, value = line.partition(":")
            if not separator or not re.fullmatch("[a-z][a-z-]*", key) or key in fields:
                raise ValueError(f"Invalid or duplicate plugin descriptor key: {key}")
            fields[key] = value.strip()
        if any(fields.get(key) != value for key, value in expected.items()):
            raise ValueError(f"Invalid server plugin identity or version: {path}")
        names = archive.namelist()
        if archive.testzip() or len(names) != len(set(names)) or not PRODUCTION_CLASSES <= set(names):
            raise ValueError(f"Invalid server plugin: {path}")
        for name in names:
            if name.endswith(".class"):
                check_class(name, archive.read(name))
    return [path]
