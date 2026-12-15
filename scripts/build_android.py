"""Build the dependency-free native Android app with official SDK tools.

The reusable signing key and its password live in ignored .local/android-signing.
No Gradle installation, Android Studio or third-party runtime libraries needed.
"""
import argparse
import os
from pathlib import Path
import secrets
import shutil
import subprocess
import sys
import xml.etree.ElementTree as ET
import zipfile


ROOT = Path(__file__).resolve().parents[1]


def run(arguments):
    subprocess.run([str(value) for value in arguments], check=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    default_sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    parser.add_argument("--sdk", type=Path, default=Path(default_sdk) if default_sdk else None)
    parser.add_argument("--java", type=Path, default=Path(os.environ["JAVA_HOME"]) if os.environ.get("JAVA_HOME") else None)
    parser.add_argument("--platform", default="android-36")
    parser.add_argument("--build-tools", default="36.0.0")
    parser.add_argument("--version-code", type=int)
    parser.add_argument("--version-name")
    parser.add_argument("--esp32", action="store_true", help="Separate ESP32 install, with its own pairing and backup")
    args = parser.parse_args()
    if args.version_code is None:
        args.version_code = 25 if args.esp32 else 23
    if not args.version_name:
        args.version_name = "1.11.0-esp32.1" if args.esp32 else (ROOT / "VERSION").read_text().strip()
    if not args.sdk or not args.java:
        parser.error("Set ANDROID_HOME and JAVA_HOME, or supply --sdk and --java")
    platform = args.sdk / "platforms" / args.platform / "android.jar"
    tools = args.sdk / "build-tools" / args.build_tools
    exe = ".exe" if os.name == "nt" else ""
    java = args.java / "bin" / ("java" + exe)
    javac = args.java / "bin" / ("javac" + exe)
    keytool = args.java / "bin" / ("keytool" + exe)
    for path in (platform, java, javac, keytool, tools / ("aapt2" + exe),
                 tools / ("zipalign" + exe), tools / "lib/d8.jar", tools / "lib/apksigner.jar"):
        if not path.is_file():
            parser.error("Missing build tool: " + str(path))

    source = ROOT / "android/app/src/main"
    build = ROOT / "android/app/build"
    build.mkdir(parents=True, exist_ok=True)
    # A unique temporary build directory avoids deleting any existing checkout files.
    import tempfile
    with tempfile.TemporaryDirectory(prefix="native-", dir=str(build)) as temporary:
        work = Path(temporary)
        classes, dex = work / "classes", work / "dex"
        classes.mkdir()
        dex.mkdir()
        resources = work / "resources.zip"
        resource_apk = work / "resources.apk"
        manifest = source / "AndroidManifest.xml"
        target = int(args.platform.split("-")[-1])
        if target >= 37:
            manifest_text = manifest.read_text(encoding="utf-8").replace(
                '<uses-permission android:name="android.permission.INTERNET" />',
                '<uses-permission android:name="android.permission.INTERNET" />\n'
                '    <uses-permission android:name="android.permission.ACCESS_LOCAL_NETWORK" />')
            manifest = work / "AndroidManifest.xml"
            manifest.write_text(manifest_text, encoding="utf-8")
        if args.esp32:
            # Keep the existing Java package but install next to the Pi app.
            name = "se.raspberryac.controller"
            namespace = "http://schemas.android.com/apk/res/android"
            ET.register_namespace("android", namespace)
            android = "{" + namespace + "}"
            root = ET.parse(manifest)
            root.getroot().set("package", name + ".esp32")
            app = root.find("application")
            app.set(android + "label", "ESP32 AC")
            app.extend(ET.parse(source.parent / "esp32/widgets.xml").getroot())
            for component in app:
                cls = component.get(android + "name", "")
                if cls.startswith("."):
                    component.set(android + "name", name + cls)
            manifest = work / "AndroidManifest.xml"
            root.write(manifest, encoding="utf-8", xml_declaration=True)
        run([tools / ("aapt2" + exe), "compile", "--dir", source / "res", "-o", resources])
        generated = work / "generated"
        generated.mkdir()
        run([tools / ("aapt2" + exe), "link", "-o", resource_apk, "--manifest", manifest,
             "--java", generated, "--custom-package", "se.raspberryac.controller",
             "-I", platform, "--min-sdk-version", "26", "--target-sdk-version", str(target),
             "-A", source / "assets", "--version-code", str(args.version_code), "--version-name", args.version_name, resources])
        java_sources = sorted((source / "java").rglob("*.java")) + list(generated.rglob("R.java"))
        # Use Java 8's compiler runtime for lambda metadata; D8 desugars it for Android.
        run([javac, "-encoding", "UTF-8", "--release", "8", "-classpath",
             platform, "-d", classes] + java_sources)
        class_jar = work / "classes.jar"
        with zipfile.ZipFile(class_jar, "w", zipfile.ZIP_DEFLATED) as archive:
            for path in classes.rglob("*.class"):
                archive.write(path, path.relative_to(classes).as_posix())
        run([java, "-cp", tools / "lib/d8.jar", "com.android.tools.r8.D8", "--min-api", "26",
             "--lib", platform, "--output", dex, class_jar])
        unsigned = work / "unsigned.apk"
        shutil.copyfile(resource_apk, unsigned)
        with zipfile.ZipFile(unsigned, "a", zipfile.ZIP_DEFLATED) as archive:
            for path in dex.glob("*.dex"):
                archive.write(path, path.name)
        aligned = work / "aligned.apk"
        run([tools / ("zipalign" + exe), "-f", "-p", "4", unsigned, aligned])

        signing = ROOT / ".local/android-signing"
        signing.mkdir(parents=True, exist_ok=True)
        keystore, password = signing / "raspberry-ac.p12", signing / "password.txt"
        if not keystore.exists():
            secret = secrets.token_urlsafe(40)
            fd = os.open(str(password), os.O_CREAT | os.O_TRUNC | os.O_WRONLY, 0o600)
            with os.fdopen(fd, "w") as out:
                out.write(secret)
            run([keytool, "-genkeypair", "-noprompt", "-storetype", "PKCS12", "-keystore", keystore,
                 "-alias", "raspberry-ac", "-keyalg", "RSA", "-keysize", "3072", "-validity", "10000",
                 "-dname", "CN=Raspberry AC", "-storepass:file", password,
                 "-keypass:file", password])
            os.chmod(keystore, 0o600)
        if not password.exists():
            parser.error("Signing password file is missing; preserve the existing key")
        output = build / "outputs/apk" / ("esp32-ac.apk" if args.esp32 else "raspberry-ac.apk")
        output.parent.mkdir(parents=True, exist_ok=True)
        run([java, "-jar", tools / "lib/apksigner.jar", "sign", "--ks", keystore,
             "--ks-key-alias", "raspberry-ac", "--ks-pass", "file:" + str(password),
             "--v4-signing-enabled", "false",
             "--out", output, aligned])
        run([java, "-jar", tools / "lib/apksigner.jar", "verify", "--verbose", output])
        print("Built %s (%d bytes)" % (output, output.stat().st_size))


if __name__ == "__main__":
    main()
