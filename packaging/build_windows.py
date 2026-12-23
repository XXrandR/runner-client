"""Build the Windows x64 offline installer from a clean Maven build. Python 3.10+."""
import hashlib
import os
from pathlib import Path
import re
import shutil
import subprocess
import urllib.request
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parent.parent
SOURCE = ROOT / "packaging"
CACHE = Path(os.environ.get("RUNNER_DOWNLOADS", ROOT / ".bundle-cache")).resolve()
TARGET = ROOT / "target"
STAGE = TARGET / "windows"
PAYLOAD = STAGE / "payload"
JRE = "OpenJDK25U-jre_x64_windows_hotspot_25.0.5.1_2.zip"
JRE_URL = "https://github.com/adoptium/temurin25-binaries/releases/download/jdk-25.0.5.1%2B2/" + JRE
WINSW_URL = "https://github.com/winsw/winsw/releases/download/v2.12.0/WinSW-x64.exe"
LICENSE_URL = "https://raw.githubusercontent.com/winsw/winsw/v2.12.0/LICENSE.txt"


def sha256(path):
    with path.open("rb") as f:
        digest = hashlib.sha256()
        for part in iter(lambda: f.read(1024 * 1024), b""):
            digest.update(part)
    return digest.hexdigest()


def download(name, url, expected):
    CACHE.mkdir(exist_ok=True, parents=True)
    target = CACHE / name
    if not target.is_file():
        temp = CACHE / (name + ".part")
        with urllib.request.urlopen(url, timeout=120) as source, temp.open("wb") as dest:
            shutil.copyfileobj(source, dest)
        if sha256(temp) != expected:
            raise ValueError(f"Unexpected download hash: {name}")
        temp.replace(target)
    if sha256(target) != expected:
        raise ValueError(f"Unexpected cached file hash: {name}")
    return target


def require(name):
    tool = shutil.which(name)
    if not tool:
        raise SystemExit(f"Required build tool missing from PATH: {name}")
    return tool


def build_runner():
    command = [require("mvn"), "-B", "-ntp", "clean", "package"]
    process = subprocess.run(command, cwd=ROOT, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    log = process.stdout.decode("utf-8", errors="replace")
    print(log, flush=True)
    process.check_returncode()
    if not re.search(r"Tests run: [1-9]\d*, Failures: 0, Errors: 0", log):
        raise ValueError("Maven did not report successful tests")
    shutil.copytree(SOURCE / "windows", STAGE)
    PAYLOAD.mkdir()
    # UTF-8 with BOM gives makensis the same input on English and Spanish Windows.
    for source in [*STAGE.glob("*.nsi"), *STAGE.glob("*.nsh")]:
        source.write_text(source.read_text(encoding="utf-8-sig"), encoding="utf-8-sig")
    cmd = STAGE / "Diagnostico.cmd"
    cmd.write_bytes(cmd.read_text(encoding="ascii").replace("\n", "\r\n").encode("ascii"))
    app = PAYLOAD / "runner.jar"
    shutil.copyfile(TARGET / "runner-1.0.0.jar", app)
    with zipfile.ZipFile(app) as jar:
        for file in ("application/command/CommandEngine", "configuration/RunnerServiceConfigLoader",
                     "infrastructure/logging/RunnerLog", "infrastructure/connectors/ConnectorRegistry"):
            jar.getinfo("com/maximus/runner/" + file + ".class")
    classes = TARGET / "demo-classes"
    classes.mkdir()
    subprocess.run([require("javac"), "--release", "25", "-encoding", "UTF-8", "-cp", app,
                    "-d", classes, SOURCE / "demo" / "LocalDemo.java"], check=True)
    subprocess.run([require("jar"), "--create", "--file", PAYLOAD / "demo.jar",
                    "-C", classes, "."], check=True)
    return log


def prepare_runtime():
    runtime = download(JRE, JRE_URL, "3260a1b9899f30ac80d737daafc053042c525249f52d066101fbf81d78d73f25")
    wrapper = download("WinSW-x64.exe", WINSW_URL, "05b82d46ad331cc16bdc00de5c6332c1ef818df8ceefcd49c726553209b3a0da")
    license_file = download("WinSW-LICENSE.txt", LICENSE_URL, "1cdf703c10a70e5973bf3acf2a5eeabe7746237155b92db2034aeae26fdf7802")
    shutil.copyfile(wrapper, PAYLOAD / "MaximusRunner.exe")
    shutil.copyfile(license_file, PAYLOAD / "WinSW-LICENSE.txt")
    with zipfile.ZipFile(runtime) as archive:
        archive.extractall(TARGET / "temurin")
    (java,) = (TARGET / "temurin").glob("*/bin/java.exe")
    java.parents[1].rename(PAYLOAD / "runtime")


def prepare_xml():
    source = (STAGE / "MaximusRunner.xml.in").read_text(encoding="utf-8")
    launchers = {
        "demo": ("Demostración local. Usa una API simulada y verifica runner.ping.",
                 r'-cp "%BASE%\runner.jar;%BASE%\demo.jar" com.maximus.demo.LocalDemo'),
        "api": ("Conecta el Runner con Externos API y gestiona los comandos de automatización.",
                r'-jar "%BASE%\runner.jar" --service "--config=%ProgramData%\MaximusRunner\config\runner.properties"')
    }
    for mode, (description, command) in launchers.items():
        value = source.replace("@@DESC@@", description).replace("@@LAUNCH@@", command)
        parsed = ET.fromstring(value)
        if parsed.findtext("id") != "MaximusRunner" or "@@" in value:
            raise ValueError("Invalid service descriptor")
        (PAYLOAD / (mode + ".xml")).write_text(value, encoding="utf-8")


def notices(log):
    components = sorted(set(re.findall(r"Including ([\w.\-+:]+) in the shaded jar", log)))
    if not components:
        raise ValueError("No runtime dependencies found in the Maven log")
    contents = [
        "Maximus Runner Client 1.0.0 | Windows x64", "",
        "Eclipse Temurin JRE 25.0.5.1+2 x64. Avisos de distribución en runtime/legal.",
        JRE_URL, "https://github.com/adoptium/temurin25-binaries/releases/tag/jdk-25.0.5.1%2B2",
        "WinSW 2.12.0 x64. Ver WinSW-LICENSE.txt.", WINSW_URL,
        "Instalador NSIS 3. https://nsis.sourceforge.io/License", "",
        "Componentes Java declarados por Maven Shade. Las dependencias conservan sus licencias.",
        *components
    ]
    (PAYLOAD / "TERCEROS.txt").write_text("\n".join(contents) + "\n", encoding="utf-8-sig")
    # Maven Shade merges license resources. Preserve originals independently.
    repo = Path(os.environ.get("MAVEN_REPO_LOCAL", Path.home() / ".m2" / "repository"))
    with zipfile.ZipFile(PAYLOAD / "AVISOS.zip", "w", zipfile.ZIP_DEFLATED) as out:
        for component in components:
            group, name, kind, version = component.split(":")
            base = repo.joinpath(*group.split("."), name, version)
            filename = name + "-" + version
            with zipfile.ZipFile(base / (filename + ".jar")) as artifact:
                for file in artifact.namelist():
                    if re.match(r"^(META-INF/)?(LICENSE|NOTICE|COPYING|DEPENDENCIES|AL2.0|LGPL2.1|COPYRIGHT)", file, re.I) and not file.endswith("/"):
                        out.writestr(filename + "/" + file, artifact.read(file))
            out.write(base / (filename + ".pom"), filename + "/pom.xml")


def main():
    os.chdir(ROOT)
    nsis = require("makensis")
    build_log = build_runner()
    prepare_runtime()
    prepare_xml()
    notices(build_log)
    subprocess.run([nsis, "setup.nsi"], cwd=STAGE, check=True)
    result = STAGE / "MaximusRunner-Setup-x64.exe"
    print(f"{result}\nSHA-256  {sha256(result)}")


if __name__ == "__main__":
    main()
