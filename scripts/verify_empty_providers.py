"""Check an internal provider-free debug APK; never weaken the release audit."""
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "native/mp3"))
from release_notices import coordinates

def require(condition, message):
    if not condition:
        raise ValueError(message)

def verify(apk_path, empty_graph, yandex_graph):
    empty_text = empty_graph.read_text()
    yandex_text = yandex_graph.read_text()
    require("project :provider-yandex" not in empty_text, "Yandex project in empty graph")
    require("project :provider-yandex" in yandex_text, "Control graph lacks Yandex project")
    empty = coordinates(empty_text)
    full = coordinates(yandex_text)
    require(any(x.startswith("com.yandex.android:authsdk:") for x in full), "Control graph lacks SDK")
    require(not any(x.startswith("com.yandex.") for x in empty), "Yandex SDK in empty graph")
    require(empty <= full, "Unexpected empty-only dependency: " + str(sorted(empty-full)))
    forbidden = (
        "Lcom/yandex/",
        "Lru/nyxor/bookfetch/Yandex",
        "Lru/nyxor/bookfetch/provider/Yandex",
        "ru.nyxor.bookfetch.provider.yandex",
        "com.yandex.authsdk",
        "api.bookmate.yandex.net",
        "comicbook.bookmate.ru",
        "93bce4cd1e4945d38dd7566b66bd3d3e",
    )
    with zipfile.ZipFile(apk_path) as apk:
        names = apk.namelist()
        dex = [name for name in names if name.startswith("classes") and name.endswith(".dex")]
        require(bool(dex), "Missing DEX")
        for name in dex + ["AndroidManifest.xml", "resources.arsc"]:
            data = apk.read(name)
            for marker in forbidden:
                require(marker.encode() not in data and marker.encode("utf-16le") not in data,
                        f"Excluded provider marker in {name}: {marker}")
    print(f"PASS: empty graph {len(empty)} coordinates, {len(dex)} DEX files; Yandex module/SDK/client ID excluded")

if __name__ == "__main__":
    require(len(sys.argv) == 4, "usage: verify_empty_providers.py APK EMPTY_GRAPH YANDEX_GRAPH")
    verify(*map(Path, sys.argv[1:]))
