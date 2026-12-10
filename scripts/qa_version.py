import os
import re
from pathlib import Path


def resolve(source):
    codes = re.findall(r'^\s*versionCode\s*=\s*if\s*\(qaBuild\)\s*([1-9][0-9]*)\s+else\s+[0-9]+\s*$', source, re.M)
    names = re.findall(r'^\s*versionName\s*=\s*if\s*\(qaBuild\)\s*"([0-9]+\.[0-9]+\.[0-9]+-alpha\.[0-9]+(?:\.[0-9]+)*-qa)"\s+else\s+"[^"]+"\s*$', source, re.M)
    if len(codes) != 1 or len(names) != 1:
        raise ValueError("Cannot resolve unique LitRes QA version from app/build.gradle.kts")
    code = int(codes[0])
    if not 1040 <= code <= 2_099_999_990 or code % 10:
        raise ValueError(f"Invalid BookFetch versionCode base: {code}")
    return code, names[0]


def main():
    try:
        code, name = resolve(Path("app/build.gradle.kts").read_text(encoding="utf-8"))
    except ValueError as exc:
        raise SystemExit(str(exc)) from exc
    with open(os.environ["GITHUB_ENV"], "a", encoding="utf-8") as env:
        env.write(f"LITRES_QA_VERSION_CODE={code}\nLITRES_QA_VERSION_NAME={name}\n")
    print(f"Expected LitRes QA version: {name} ({code})")


if __name__ == "__main__":
    main()
