#!/usr/bin/env python3
"""Build-only QA overlay and strict manifest checks. No distribution credentials."""
import os
import sys
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

ANDROID = "http://schemas.android.com/apk/res/android"
TOOLS = "http://schemas.android.com/tools"
A = "{" + ANDROID + "}"
T = "{" + TOOLS + "}"
PACKAGE = "ru.nyxor.bookfetch.qa" + (".media" if os.environ.get("BOOKFETCH_PHYSICAL_QA_MODE") == "media" else "")
ET.register_namespace("android", ANDROID)
ET.register_namespace("tools", TOOLS)


def require(condition, message):
    if not condition:
        raise ValueError(message)


def name(node):
    return node.get(A + "name", "")


def browsable(component):
    return any(name(category) == "android.intent.category.BROWSABLE"
               for category in component.findall("intent-filter/category"))


def prepare(aar, gradle, overlay):
    with zipfile.ZipFile(aar) as archive:
        manifest = ET.fromstring(archive.read("AndroidManifest.xml"))
    package = manifest.get("package", "")
    app = manifest.find("application")
    require(app is not None, "Missing SDK application")
    callbacks = [node for node in app if browsable(node)]
    require(any(name(node).endswith(".ChromeTabDataActivity") or
                name(node) == "ChromeTabDataActivity" for node in callbacks),
            "Expected SDK OAuth callback not found")
    require(all(node.tag in {"activity", "activity-alias"} for node in callbacks),
            "Unexpected SDK callback component")
    base = ET.Element("manifest")
    target = ET.SubElement(base, "application", {A + "label": "BookFetch QA",
                                                T + "replace": "android:label"})
    empty = ET.tostring(base, encoding="unicode")
    for node in callbacks:
        component = name(node)
        require(bool(component), "Unnamed SDK callback")
        if component.startswith("."):
            require(bool(package), "Missing SDK package")
            component = package + component
        elif "." not in component:
            require(bool(package), "Missing SDK package")
            component = package + "." + component
        ET.SubElement(target, node.tag, {A + "name": component, T + "node": "remove"})
    overlay.parent.mkdir(parents=True, exist_ok=True)
    require(not overlay.exists(), "Existing debug manifest would be overwritten")
    overlay.write_text(ET.tostring(base, encoding="unicode") + "\n")
    overlay.with_name("empty-manifest.xml.tmp").write_text(empty + "\n")
    data = gradle.read_text()
    anchor = '    val ciDebugKey = System.getenv("BOOKFETCH_CI_DEBUG_KEYSTORE")'
    require(data.count(anchor) == 1, "Gradle QA patch anchor missing")
    gradle.write_text(data.replace(anchor, '    buildTypes.getByName("debug") {\n'
                                  f'        applicationIdSuffix = "{PACKAGE.removeprefix("ru.nyxor.bookfetch")}"\n'
                                  '        versionNameSuffix = "-qa"\n'
                                  '    }\n' + anchor))


def verify(app_file, test_file):
    app_manifest, test_manifest = (ET.parse(p).getroot() for p in (app_file, test_file))
    all_authorities = []
    for manifest, package in ((app_manifest, PACKAGE), (test_manifest, PACKAGE + ".test")):
        require(manifest.get("package") == package, "Wrong package: " + str(manifest.get("package")))
        app = manifest.find("application")
        require(app is not None and app.get(A + "debuggable") == "true", "Not debuggable")
        require(not any(browsable(node) for node in app), "External BROWSABLE handler remains")
        require(not any(name(node).endswith("ChromeTabDataActivity") for node in app),
                "SDK callback remains")
        for provider in app.findall("provider"):
            values = provider.get(A + "authorities", "").split(";")
            require(all(v.startswith(package + ".") for v in values),
                    "Non-isolated provider authority: " + repr(values))
            all_authorities.extend(values)
    require(len(all_authorities) == len(set(all_authorities)), "Duplicate authorities")
    instrumentation = test_manifest.findall("instrumentation")
    require(len(instrumentation) == 1 and
            instrumentation[0].get(A + "targetPackage") == PACKAGE and
            name(instrumentation[0]) == "androidx.test.runner.AndroidJUnitRunner",
            "Wrong instrumentation target/runner")
    require(not app_manifest.findall("instrumentation"), "Unexpected app instrumentation")
    print("PASS: isolated app/test packages, authorities, target and no OAuth callback")


if __name__ == "__main__":
    command, *args = sys.argv[1:]
    if command == "prepare":
        prepare(*map(Path, args))
    elif command == "verify":
        verify(*map(Path, args))
    else:
        raise SystemExit("Unknown command")
