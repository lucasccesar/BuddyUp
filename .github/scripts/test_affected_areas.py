import unittest

from affected_areas import affected_areas


class AffectedAreasTest(unittest.TestCase):
    def test_web_only_change(self):
        self.assertEqual(
            affected_areas(["web/src/App.tsx"]),
            {"backend": False, "web": True, "mobile": False},
        )

    def test_shared_contract_runs_every_area(self):
        self.assertEqual(
            affected_areas(["api/openapi.yaml"]),
            {"backend": True, "web": True, "mobile": True},
        )

    def test_unknown_root_file_runs_every_area(self):
        self.assertEqual(
            affected_areas(["new-shared-config.yaml"]),
            {"backend": True, "web": True, "mobile": True},
        )

    def test_documentation_only_skips_builds(self):
        self.assertEqual(
            affected_areas(["docs/guia.md", "README.md"]),
            {"backend": False, "web": False, "mobile": False},
        )


if __name__ == "__main__":
    unittest.main()
