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
                server_assets(folder)
            for name, has_main in [("Other", True), ("DeathSwap", False), ("DeathSwap", True)]:
                with ZipFile(path, "w") as jar:
                    jar.writestr("plugin.yml", f"name: {name}\nmain: example.Plugin\n")
                    if has_main:
                        jar.writestr("example/Plugin.class", b"fixture")
                if name == "DeathSwap" and has_main:
                    self.assertEqual(server_assets(folder), [path])
                else:
                    with self.assertRaises(ValueError):
                        server_assets(folder)

    @patch.dict(os.environ, INCLUDE_SERVER_PLUGIN="false")
    def test_fabric_only_validation_remains_available(self):
        with tempfile.TemporaryDirectory() as folder:
            self.assertEqual(server_assets(folder), [])
