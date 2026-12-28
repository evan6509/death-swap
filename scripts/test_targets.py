"""All Minecraft deliverables must carry exact, matching target metadata."""
import json
import tempfile
import unittest
from zipfile import ZipFile

import test_release_safety
from package_release import stage
from test_release import EXPECTED_TARGETS, release_names
from verify_mod_jar import verify
from verify_release_assets import verify as verify_release


class TargetTests(unittest.TestCase):
    def fixture(self, folder):
        return test_release_safety.ArtifactSafetyTests().fixture(folder)

    def test_exact_targets_and_dependency_floors(self):
        with tempfile.TemporaryDirectory() as folder:
            root = self.fixture(folder)
            for target in EXPECTED_TARGETS:
                directory = 'build/libs' if target == '26.2' else f'build/{target}/libs'
                with self.subTest(target=target):
                    jar, metadata = verify(root / directory, '1.0.1', minecraft=target)
                    self.assertEqual(metadata['depends']['minecraft'], target)
                    self.assertEqual(jar.name, f'death-swap-1.0.1+mc{target}.jar')
                    data = jar.read_bytes()
                    with ZipFile(jar) as archive:
                        entries = {name: archive.read(name) for name in archive.namelist()}
                    for key, wrong in [('minecraft', '>=26.2'), ('fabric-api', '>=0.1'),
                                       ('fabricloader', '>=0.1')]:
                        altered = json.loads(entries['fabric.mod.json'])
                        altered['depends'][key] = wrong
                        with ZipFile(jar, 'w') as archive:
                            for name, content in entries.items():
                                archive.writestr(name, json.dumps(altered) if name == 'fabric.mod.json' else content)
                        with self.assertRaises(ValueError):
                            verify(root / directory, '1.0.1', minecraft=target)
                        jar.write_bytes(data)
            for unsupported in ('26.4-rc-2', '26.4.1-rc-4', '26.4.2', '26.5'):
                with self.assertRaisesRegex(ValueError, 'Unsupported Minecraft'):
                    verify(root / 'build/libs', '1.0.1', minecraft=unsupported)

    def test_release_contains_all_mods_and_original_docker_path(self):
        with tempfile.TemporaryDirectory() as folder:
            root = self.fixture(folder)
            assets = stage(root, root / 'release', '1.0.1')
            self.assertEqual({asset.name for asset in assets}, set(release_names('1.0.1')[:-2]))

    def test_missing_target_cannot_stage_release(self):
        for target in EXPECTED_TARGETS:
            with self.subTest(target=target), tempfile.TemporaryDirectory() as folder:
                root = self.fixture(folder)
                directory = 'build/libs' if target == '26.2' else f'build/{target}/libs'
                (root / directory / f'death-swap-1.0.1+mc{target}.jar').unlink()
                with self.assertRaisesRegex(ValueError, 'Missing or empty distributable'):
                    stage(root, root / 'release', '1.0.1')

    def test_patch_release_cannot_be_replaced_with_base_jar(self):
        with tempfile.TemporaryDirectory() as folder:
            root = self.fixture(folder)
            output = root / 'release'
            stage(root, output, '1.0.1')
            base = output / 'death-swap-1.0.1+mc26.4.jar'
            patch = output / 'death-swap-1.0.1+mc26.4.1.jar'
            patch.write_bytes(base.read_bytes())
            with self.assertRaisesRegex(ValueError, 'embedded version'):
                verify_release(output, '1.0.1')

    def test_gametest_command_adapter_cannot_ship(self):
        with tempfile.TemporaryDirectory() as folder:
            root = self.fixture(folder)
            directory = root / 'build/26.4/libs'
            with ZipFile(directory / 'death-swap-1.0.1+mc26.4.jar', 'a') as jar:
                jar.writestr('com/deathswap/TestCommands.class', b'test')
            with self.assertRaisesRegex(ValueError, 'Test code'):
                verify(directory, '1.0.1', minecraft='26.4')


if __name__ == '__main__':
    unittest.main()
