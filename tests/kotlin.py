# SPDX-License-Identifier: Apache-2.0
"""Resolve Kotlin's compiler classpath offline unless --fetch is requested."""
import hashlib
import os
from pathlib import Path
import shutil
import sys
import tempfile
from urllib.request import urlopen

SDK = Path(os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT") or "/usr/lib/android-sdk")
ANDROID = Path(os.getenv("ANDROID_JAR") or SDK / "platforms/android-35/android.jar")
GRADLE = Path(os.getenv("GRADLE_USER_HOME") or Path.home() / ".gradle") / "caches/modules-2/files-2.1"
CACHE = Path(os.getenv("XDG_CACHE_HOME") or Path.home() / ".cache") / "takt"
# Maven coordinates and SHA-256. Keep the standard library first for the test runtime.
JARS = {
    "org.jetbrains.kotlin:kotlin-stdlib:2.1.20": "1bcc74e8ce84e2c25eaafde10f1248349cce3062b6e36978cbeec610db1e930a",
    "org.jetbrains.kotlin:kotlin-compiler-embeddable:2.1.20": "c54a00718c8c0e3ee858bf42771c7f401c5e3c1738861e18e9536371042fa1b3",
    "org.jetbrains.kotlin:kotlin-script-runtime:2.1.20": "ae4397fbb3aa2a1ada09290e753bba99a4114548977c3115526b9958f4cb1a04",
    "org.jetbrains.kotlin:kotlin-daemon-embeddable:2.1.20": "d9e83df1d847a201ba3c016a786ced091be9503997d09f6a9cf1796ee489f374",
    "org.jetbrains.kotlin:kotlin-reflect:1.6.10": "3277ac102ae17aad10a55abec75ff5696c8d109790396434b496e75087854203",
    "org.jetbrains.intellij.deps:trove4j:1.0.20200330": "c5fd725bffab51846bf3c77db1383c60aaaebfe1b7fe2f00d23fe1b7df0a439d",
    "org.jetbrains:annotations:23.0.0": "7b0f19724082cbfcbc66e5abea2b9bc92cf08a1ea11e191933ed43801eb3cd05",
    "org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.8.0": "9860906a1937490bf5f3b06d2f0e10ef451e65b95b269f22daf68a3d1f5065c5",
}


def jdk():
    home = os.getenv("JDK21_HOME") or os.getenv("JAVA_HOME")
    debian = Path("/usr/lib/jvm/java-21-openjdk-amd64")
    if not home and not debian.is_dir():
        javac = shutil.which("javac")
        if javac:
            home = Path(javac).resolve().parents[1]
    root = Path(home or debian).resolve()
    if not (root / "bin/javac").is_file():
        raise SystemExit("Set JAVA_HOME to a JDK 21 installation.")
    return root


def resolve(coordinate, expected, fetch):
    group, artifact, version = coordinate.split(":")
    name = f"{artifact}-{version}.jar"
    local = CACHE / name
    gradle = GRADLE / group / artifact / version
    for path in [local, *gradle.glob(f"*/{name}")]:
        if path.is_file() and hashlib.sha256(path.read_bytes()).hexdigest() == expected:
            return path
    if not fetch:
        raise SystemExit(f"Missing or invalid {name}. Run python3 tests/kotlin.py --fetch")
    url = f"https://repo.maven.apache.org/maven2/{group.replace('.', '/')}/{artifact}/{version}/{name}"
    print(f"Fetching {name}", file=sys.stderr)
    try:
        with urlopen(url, timeout=60) as response:
            data = response.read()
    except OSError as error:
        raise SystemExit(f"Cannot fetch {url}: {error}")
    if hashlib.sha256(data).hexdigest() != expected:
        raise SystemExit(f"SHA-256 mismatch for {name}")
    CACHE.mkdir(exist_ok=True, parents=True)
    with tempfile.NamedTemporaryFile(dir=CACHE, delete=False) as tmp:
        tmp.write(data)
    os.replace(tmp.name, local)
    return local


def classpath(fetch=False):
    return os.pathsep.join(str(resolve(key, digest, fetch).resolve()) for key, digest in JARS.items())


if __name__ == "__main__":
    if sys.argv[1:] == ["--fetch"]:
        classpath(fetch=True)
        print("Kotlin dependencies verified.")
    elif len(sys.argv) == 1:
        if not ANDROID.is_file():
            raise SystemExit(f"Missing {ANDROID}. Set ANDROID_HOME or ANDROID_JAR.")
        print(jdk(), ANDROID, classpath(), sep="\n")
    else:
        raise SystemExit("Usage: python3 tests/kotlin.py [--fetch]")
