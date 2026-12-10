import unittest
from qa_version import resolve


def fixture(code=2030, name="1.2.0-alpha.70.2.1-qa"):
    return f'    versionCode = if (qaBuild) {code} else 1190\n    versionName = if (qaBuild) "{name}" else "1.1.1"\n'


class QaVersionTest(unittest.TestCase):
    def test_numeric_alpha_components(self):
        for suffix in ("70", "70.2", "70.2.1", "70.2.1.4"):
            with self.subTest(suffix=suffix):
                name = f"1.2.0-alpha.{suffix}-qa"
                self.assertEqual((2030, name), resolve(fixture(name=name)))

    def test_invalid_abi_base(self):
        for code in (2021, 1030, 2100000000):
            with self.subTest(code=code), self.assertRaises(ValueError):
                resolve(fixture(code=code))

    def test_reject_invalid_names(self):
        for name in ("1.2.0-alpha.70..2-qa", "1.2.0-alpha.70.2", "1.2.0-alpha.70.x-qa", "1.2.0-stable"):
            with self.subTest(name=name), self.assertRaises(ValueError):
                resolve(fixture(name=name))

    def test_reject_missing_or_duplicate_declarations(self):
        for source in ("", fixture() * 2, fixture().splitlines()[0]):
            with self.subTest(source=source), self.assertRaises(ValueError):
                resolve(source)


if __name__ == "__main__":
    unittest.main()
