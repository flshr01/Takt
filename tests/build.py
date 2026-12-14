#!/usr/bin/env python3
"""Build + dex a local unsigned NotGameTurbo smoke artifact with API37 resources and local SDK stubs."""
import argparse, os, re, shutil, subprocess, sys, tempfile, zipfile
import xml.etree.ElementTree as ET
from pathlib import Path

sys.dont_write_bytecode = True
import kotlin


def d8_jar():
    if os.getenv("R8_JAR"):
        return Path(os.environ["R8_JAR"]).resolve()
    # Older SDK build-tools bundle a D8 that cannot read Kotlin 2.1 metadata.
    jars = list(kotlin.SDK.glob("cmdline-tools/*/lib/r8.jar"))
    if not jars:
        raise SystemExit("Set R8_JAR to a compatible R8, e.g. cmdline-tools/19.0/lib/r8.jar.")
    def version(path):
        name = path.parents[1].name
        return name == "latest", [int(n) for n in re.findall(r"\d+", name)]
    return max(jars, key=version).resolve()


arg = argparse.ArgumentParser(description=__doc__)
arg.add_argument("source", nargs="?", type=Path, default=Path(__file__).resolve().parents[1])
arg.add_argument("--framework", type=Path, required=True, help="Path to the target framework-res.apk")
arg.add_argument("--android", type=Path, default=kotlin.ANDROID)
arg.add_argument("--out-root", type=Path, default=Path(tempfile.gettempdir()))
args=arg.parse_args()
src=args.source.resolve()
framework=args.framework.resolve()
sdk=args.android.resolve()
jhome=kotlin.jdk()
jars=kotlin.classpath()
stdlib=jars.split(os.pathsep, 1)[0]
d8=d8_jar()
aapt2=shutil.which(os.getenv("AAPT2") or "aapt2")
if not aapt2:
    arg.error("Set AAPT2 to the aapt2 executable or put it on PATH.")
aapt2=Path(aapt2).resolve()
for path, option in ((sdk, "--android"), (framework, "--framework"), (d8, "R8_JAR")):
    if not path.is_file():
        arg.error(f"{option}: missing {path}")
if not src.is_dir() or not args.out_root.is_dir():
    arg.error("source and --out-root must be existing directories")
work=Path(tempfile.mkdtemp(prefix='build-',dir=args.out_root.resolve()))
print('Smoke directory', work, flush=True)
os.environ.update({"TMPDIR":str(work),"JAVA_HOME":str(jhome)})
def cp(items):
    return os.pathsep.join(map(str,items))
def run(*cmd):
    subprocess.run(cmd,cwd=work,check=True)
def java(*cmd):
    run(jhome/"bin/java","-XX:-UsePerfData","-Xmx1800m",f"-Djava.io.tmpdir={work}",*cmd)
def check():
    # Capture inputs in private storage to isolate the build from concurrent edits.
    for directory in ("src","res"):
        shutil.copytree(src/directory,work/directory)
    shutil.copyfile(src/"AndroidManifest.xml",work/"AndroidManifest.xml")
    manifest = ET.parse(work/"AndroidManifest.xml").getroot()
    pkg = manifest.get("package")
    if pkg!="com.grewal.notgamemode":
        raise ValueError(f"Unexpected manifest package {pkg}")
    namespace = "{http://schemas.android.com/apk/res/android}"
    launcher = manifest.find("application/activity[@android:name='.GameModeActivity']",
                             {"android": namespace[1:-1]})
    for item in (manifest.find("application"), launcher):
        if item is None or item.get(namespace+"label") != "@string/app_name":
            raise ValueError("Missing localized app or launcher label")
    labels = {}
    for xml in (work/"res").glob("values*/*.xml"):
        for node in ET.parse(xml).getroot():
            if node.tag not in ("string", "plurals", "string-array"):
                continue
            name = node.get("name")
            text = "".join(node.itertext()).strip()
            if xml.parent.name != "values" or not text or name in labels:
                raise ValueError(f"Expected one default English resource for {name} in {xml}")
            if re.search(r"[\u0400-\u04ff]|\bZen\b", text, re.I):
                raise ValueError(f"Unexpected legacy text in {name}")
            labels[name] = text
    for name, label in {"app_name": "Takt", "cancel": "Cancel", "phone_profile": "Phone profile",
                        "screen_off_eco": "Sleep saver", "license": "License & credits"}.items():
        if labels.get(name) != label:
            raise ValueError(f"Unexpected label for {name}")
    if not all(name in labels.get("credits", "") for name in
               ("Developed by flshr01", "NotGameTurbo by AdarshGrewal and contributors",
                "The LineageOS Project", "Fakhri Adi Saputra", "ByteDance IconPark")):
        raise ValueError("Missing Takt or upstream attribution")
    if not labels.get("danger_warning"):
        raise ValueError("Missing warning")
    print("Verified",len(labels),"English-only labels, launcher, credits and warning",flush=True)
    files = sorted((work/"src").rglob("*.kt"))
    if not files:
        raise ValueError("No Kotlin sources")
    code = "\n".join(p.read_text() for p in files)
    if "android.R.string." in code or "Locale.setDefault(" in code:
        raise ValueError("Unexpected system label or process locale change")
    if 'setLocale(Locale.ENGLISH)' not in code or 'setLayoutDirection(Locale.ENGLISH)' not in code:
        raise ValueError("Missing activity-local English configuration")
    used = set(re.findall(r"R\.string\.(\w+)",code)) | {"app_name","scope_summary"}
    if used != labels.keys():
        raise ValueError(f"Unused or missing strings: {used ^ labels.keys()}")
    run(aapt2,"compile","--dir","res","-o","res.zip")
    run(aapt2,"link","-I",framework,"--manifest","AndroidManifest.xml","--target-sdk-version","37","--java","gen","-o","res.apk","res.zip")
    with zipfile.ZipFile(work/"res.zip") as z:
        print("AAPT2 compiled + linked",len(z.namelist()),"resources using",framework.name,flush=True)
    java_out = work/"resources"
    java_out.mkdir()
    run(jhome/"bin/javac","-J-XX:-UsePerfData","--release","17","-proc:none","-d",java_out,*sorted((work/"gen").rglob("*.java")))
    print("Kotlin 2.1.20,",len(files),"sources,",sdk,flush=True)
    java("-cp",jars,"org.jetbrains.kotlin.cli.jvm.K2JVMCompiler","-no-stdlib","-no-reflect","-jvm-target","17","-cp",cp([stdlib,sdk,java_out]),"-d","code",*files)
    names=[]
    for component in manifest.find("application"):
        if component.tag not in {"activity","service","receiver","provider"}:
            continue
        name=component.get(namespace+"name")
        name = pkg + name if name.startswith(".") else name
        names.append(name)
        if not (work/"code"/(name.replace(".","/")+".class")).is_file():
            raise ValueError(f"Missing manifest class {name}")
    print("Verified",len(names),"manifest components",flush=True)
    with zipfile.ZipFile(work/"module.jar","w",zipfile.ZIP_DEFLATED) as z:
        for dir_ in (java_out,work/"code"):
            for file in sorted(dir_.rglob("*.class")):
                z.write(file,file.relative_to(dir_))
    (work/"dex").mkdir()
    min_api = manifest.find("uses-sdk").get(namespace + "minSdkVersion")
    java("-cp",d8,"com.android.tools.r8.D8","--release","--min-api",min_api,"--lib",sdk,"--output","dex","module.jar",stdlib)
    out=work/"NotGameTurbo-unsigned-smoke.apk"
    shutil.copyfile(work/"res.apk",out)
    dex=sorted((work/"dex").glob("classes*.dex"))
    assert dex
    with zipfile.ZipFile(out,"a") as apk:
        for file in dex:
            apk.write(file,file.name,compress_type=zipfile.ZIP_DEFLATED)
    with zipfile.ZipFile(out) as apk:
        if apk.testzip(): raise RuntimeError("Bad CRC")
        if apk.read("res/raw/apache_license.txt") != (src/"LICENSE").read_bytes():
            raise ValueError("APK license text does not match the repository LICENSE")
        print("Verified embedded Apache 2.0 text", flush=True)
        data=b"".join(apk.read(f.name) for f in dex)
        for name in names:
            if ("L"+name.replace(".","/")+";").encode() not in data:
                raise ValueError("Missing DEX class " + name)
    print("PASS",len(files),"Kotlin sources,",len(dex),"DEX, unsigned local smoke artifact only:",out,flush=True)
try:
    check()
except subprocess.CalledProcessError as e:
    raise SystemExit(f"FAIL {Path(e.cmd[0]).name} exit status {e.returncode}, see {work}")
