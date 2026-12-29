"""Exercise the combined release independently of game and Gradle caches."""
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "scripts"))
from server_asset import FILENAME, PRODUCTION_CLASSES, server_assets
from test_release_safety import fixture_class


class ServerAssetTests(unittest.TestCase):
    @patch.dict(os.environ, INCLUDE_SERVER_PLUGIN="true")
    def test_combined_release_requires_the_correct_plugin(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / FILENAME
            with self.assertRaises(ValueError):
                server_assets(folder, "1.2.3")
            for version, complete, extra in (
                    ("1.0.0", True, ""), ("1.2.3", False, ""), ("1.2.3", True, ""),
                    ("1.2.3", True, "version: '2.0.0'"), ("1.2.3", True, "main: other.Plugin"),
                    ("1.2.3", True, "name: Other"), ("1.2.3", True, r'"ma\u0069n": other.Plugin')):
                with ZipFile(path, "w") as jar:
                    jar.writestr("plugin.yml", f"name: DeathSwap\nmain: com.deathswap.DeathSwapPlugin\nversion: '{version}'\n{extra}\n")
                    for name in PRODUCTION_CLASSES:
                        if complete or not name.endswith("/RegionPlatform.class"):
                            jar.writestr(name, fixture_class(name))
                if version == "1.2.3" and complete and not extra:
                    self.assertEqual(server_assets(folder, "1.2.3"), [path])
                else:
                    with self.assertRaises(ValueError):
                        server_assets(folder, "1.2.3")

    @patch.dict(os.environ, INCLUDE_SERVER_PLUGIN="false")
    def test_fabric_only_validation_remains_available(self):
        with tempfile.TemporaryDirectory() as folder:
            self.assertEqual(server_assets(folder, "1.2.3"), [])
