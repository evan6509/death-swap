"""Exercise the combined release independently of game and Gradle caches."""
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "scripts"))
from server_asset import FILENAME, server_assets


class ServerAssetTests(unittest.TestCase):
    @patch.dict(os.environ, INCLUDE_SERVER_PLUGIN="true")
    def test_combined_release_requires_the_correct_plugin(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / FILENAME
            with self.assertRaises(ValueError):
                server_assets(folder, "1.0.1")
            for defect in ("name", "main", "version", "adapter", "bytecode", None):
                name = "Other" if defect == "name" else "DeathSwap"
                main = "example.Plugin" if defect == "main" else "com.deathswap.DeathSwapPlugin"
                version = "1.0.0" if defect == "version" else "1.0.1"
                with ZipFile(path, "w") as jar:
                    jar.writestr("plugin.yml", f"name: {name}\nmain: {main}\nversion: '{version}'\nfolia-supported: true\n")
                    for entry in ("com/deathswap/DeathSwapPlugin", "com/deathswap/RegionPlatform"):
                        if defect == "adapter" and entry.endswith("RegionPlatform"):
                            continue
                        header = bytes.fromhex("cafebabe00000045")
                        jar.writestr(entry + ".class", b"fixture" if defect == "bytecode" else header + entry.encode())
                with self.subTest(defect=defect):
                    if defect is None:
                        self.assertEqual(server_assets(folder, "1.0.1"), [path])
                    else:
                        with self.assertRaises(ValueError):
                            server_assets(folder, "1.0.1")

    @patch.dict(os.environ, INCLUDE_SERVER_PLUGIN="false")
    def test_fabric_only_validation_remains_available(self):
        with tempfile.TemporaryDirectory() as folder:
            self.assertEqual(server_assets(folder, "1.0.1"), [])
