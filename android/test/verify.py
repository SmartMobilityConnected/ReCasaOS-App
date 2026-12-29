"""Verify the assembled APK against every dashboard input and the build identity."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[2]
META = json.loads((ROOT / "APP_PROJECT.json").read_text(encoding="utf-8"))
PRODUCT = ROOT / "_work/ui/build/sysroot/var/lib/casaos/www"
PHONE = ROOT / "android/app/src/main/assets"


def require(condition, label):
    if not condition:
        raise RuntimeError(label)


def verify(apk, tools, variant):
    preview = variant == "debug"
    expected = "preview" if preview else "main"
    require((ROOT / "_work/variant").read_text() == expected, "Variant mismatch")
    suffix = {"release": "", "staging": ".staging", "debug": ".preview"}[variant]
    product_id = META["application_id"] + suffix
    version = META["version"] + suffix.replace(".", "-")
    badging = subprocess.check_output([tools / "aapt2.exe", "dump", "badging", apk], text=True, encoding="utf-8", errors="replace")
    require("package: name='" + product_id + "'" in badging, "Wrong application ID")
    require(f"versionCode='{META['version_code']}'" in badging and f"versionName='{version}'" in badging, "Version mismatch")
    require(("application-debuggable" in badging) == preview, "Debug flag mismatch")
    require("android.permission.MANAGE_EXTERNAL_STORAGE" in badging, "Missing file-manager option")
    require("android.permission.REQUEST_INSTALL_PACKAGES" in badging, "Missing update permission")
    manifest = subprocess.check_output([tools / "aapt2.exe", "dump", "xmltree", apk, "--file", "AndroidManifest.xml"],
                                       text=True, encoding="utf-8", errors="replace")
    require(product_id + ".updates" in manifest and "androidx.core.content.FileProvider" in manifest,
            "Missing per-app update provider")
    require(product_id + ".device" in manifest and "local.recasaos.mobile.LocalReadProvider" in manifest,
            "Missing per-file read provider")
    for unwanted in ("READ_EXTERNAL_STORAGE", "WRITE_EXTERNAL_STORAGE",
                     "ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION", "QUERY_ALL_PACKAGES"):
        require("android.permission." + unwanted not in badging, "Unexpected permission " + unwanted)
    require("targetSdkVersion:'36'" in badging and "minSdkVersion:'26'" in badging, "SDK mismatch")
    subprocess.run([tools / "zipalign.exe", "-c", "-P", "16", "4", apk], check=True)
    signing = subprocess.check_output(["java", "-jar", tools / "lib/apksigner.jar", "verify", "--verbose", "--print-certs", apk],
                                      encoding="utf-8", errors="replace")
    require("Verified using v2 scheme (APK Signature Scheme v2): true" in signing, "Missing v2 signature")
    cert = re.search(r"Signer #1 certificate SHA-256 digest: ([0-9a-fA-F]+)", signing).group(1).lower()
    if variant == "release":
        require("Android Debug" not in signing, "Debug certificate")
        pinned = META.get("signing", {}).get("certificate_sha256")
        if pinned:
            require(cert == pinned.lower(), "Signing certificate changed")
    with ZipFile(apk) as archive:
        require(archive.testzip() is None, "Damaged APK")
        require(not any(p.lower().endswith(('.cer','.der','.crt')) for p in archive.namelist()),
                "Server certificate in generic package")
        for path in archive.namelist():
            if re.fullmatch(r"classes\d*\.dex", path):
                dex = archive.read(path)
                for marker in (b"/FileApiChecks;", b"/SessionChecks;", b"/Checks;", b"127.0.0.1:39149"):
                    require(marker not in dex, "Instrumentation code in app")
                if not preview:
                    require(b"127.0.0.1:39147" not in dex, "Native test backend in production")
        entries = [p for p in archive.namelist() if p.startswith("assets/") and not p.endswith("/")]
        expected_files = {}
        for folder in (PRODUCT, PHONE):
            for file in folder.rglob("*"):
                if not file.is_file() or file.name.startswith("."):
                    continue
                key = "assets/" + file.relative_to(folder).as_posix()
                require(key not in expected_files, "Duplicate input " + key)
                expected_files[key] = file
        # AndroidX contributes ART profiles. Verify both generated files byte
        # for byte against the matching Gradle outputs just like dashboard assets.
        task = 'compile' + variant.title() + 'ArtProfile'
        intermediates = ROOT / 'android/app/build/intermediates'
        for folder, filename in [('binary_art_profile', 'baseline.prof'),
                                 ('binary_art_profile_metadata', 'baseline.profm')]:
            profile = intermediates / folder / variant / task / filename
            if profile.is_file():
                expected_files['assets/dexopt/' + filename] = profile
        missing = sorted(set(expected_files) - set(entries))
        require(not missing, "Missing packaged assets " + str(missing[:8]))
        require(not (set(entries) - set(expected_files)), "Additional unverified assets")
        for key, file in expected_files.items():
            require(archive.read(key) == file.read_bytes(), "Bundled content mismatch " + key)
        for key in ("index.html", "phone/mobile.js", "phone/mobile.css", "phone/order.js", "phone/files.js",
                    "phone/handoff.html", "phone/handoff.js", "legal/LICENSE.txt", "legal/NOTICE.txt", "js/custom.js"):
            require("assets/" + key in entries, "Incomplete delivery " + key)
        require(not any(p.lower().endswith((".jks", ".p12", ".pem", ".key", ".ps1", ".py", ".map", ".keystore"))
                        for p in archive.namelist()), "Unexpected development or private file")
        if not preview:
            for path in entries:
                if path.endswith(".js"):
                    content = archive.read(path)
                    for marker in (b"127.0.0.1:39147", b"127.0.0.1:39149", b"/preview/blinko", b"ReCasaOS preview ready"):
                        require(marker not in content, "Test backend in production")
        print(f"{product_id} {version} code {META['version_code']} | {len(entries)} assets match | aligned, signed")
        print("Certificate SHA-256", cert)
        print("APK SHA-256", hashlib.sha256(apk.read_bytes()).hexdigest())


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("variant", choices=["debug", "staging", "release"])
    parser.add_argument("apk", type=Path)
    parser.add_argument("tools", type=Path)
    args = parser.parse_args()
    verify(args.apk, args.tools, args.variant)
