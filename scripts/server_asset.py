"""Validate the server edition when preparing or checking a combined release."""
import os
from pathlib import Path
from zipfile import ZipFile

FILENAME = "death-swap-server.jar"


def server_assets(directory):
    # Standalone Fabric packaging and historical releases use the original set.
    if os.environ.get("INCLUDE_SERVER_PLUGIN") != "true":
        return []
    path = Path(directory) / FILENAME
    if path.is_symlink() or not path.is_file():
        raise ValueError(f"Missing server plugin {path}")
    with ZipFile(path) as archive:
        descriptor = archive.read("plugin.yml").decode().splitlines()
        if archive.testzip() or "name: DeathSwap" not in descriptor:
            raise ValueError(f"Invalid server plugin {path}")
        main, = [line.split(":", 1)[1].strip() for line in descriptor if line.startswith("main:")]
        if main.replace(".", "/") + ".class" not in archive.namelist():
            raise ValueError(f"Missing plugin entrypoint in {path}")
    return [path]
