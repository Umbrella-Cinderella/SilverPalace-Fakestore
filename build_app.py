#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
离线构建「白银之城 · 免Play一键启动器」Android 应用（不依赖 Gradle）。

用法：
    python build_app.py                # 构建 build/SPLauncher.apk
    python build_app.py --install      # 构建并安装到唯一已连接 root 设备
    python build_app.py --payload X.json   # 自定义内置默认 payload
"""
import argparse
import base64
import glob
import json
import os
import re
import shutil
import subprocess
import sys
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
SDK = os.environ.get("ANDROID_HOME", r"D:/android-sdk")
BT = os.path.join(SDK, "build-tools", "36.0.0")
ANDROID_JAR = os.path.join(SDK, "platforms", "android-36", "android.jar")
JBR = os.environ.get("JAVA_HOME", r"D:/androidstudio/jbr") + "/bin"
ADB = shutil.which("adb") or r"D:/adb-a/platform-tools/adb.exe"

APP = os.path.join(HERE, "app")
FAKE = os.path.join(HERE, "fakeplay_src")
BUILD = os.path.join(HERE, "build")
KS = os.path.join(BUILD, "sp.keystore")
LIBS = os.path.join(HERE, "libs")
SHIZUKU_JARS = [os.path.join(LIBS, "aidl_extract", "classes.jar"),
                os.path.join(LIBS, "api_extract", "classes.jar"),
                os.path.join(LIBS, "provider_extract", "classes.jar")]
DEFAULT_PAYLOAD_SRC = r"E:/sliverpalace/mobile-auth/fakevending/src/com/android/vending/Payload.java"


def run(args, quiet=False):
    args = [str(a) for a in args]
    if not quiet:
        print("$", " ".join(args))
    r = subprocess.run(args, capture_output=True, text=True, encoding="utf-8", errors="replace")
    if r.returncode != 0:
        print("STDOUT:", r.stdout[-3000:])
        print("STDERR:", r.stderr[-3000:])
        raise RuntimeError("命令失败: " + args[0])
    if not quiet and r.stdout.strip():
        print(r.stdout.strip()[:600])
    return r.stdout


def java_files(root):
    out = []
    for d, _, fs in os.walk(root):
        for f in fs:
            if f.endswith(".java"):
                out.append(os.path.join(d, f))
    return sorted(out)


def compile_java(src_roots, gen_dir, classes_dir, out_jar, extra_jars=None):
    extra_jars = extra_jars or []
    jf = []
    for r in src_roots:
        jf += java_files(r)
    cp = ANDROID_JAR + (os.pathsep + os.pathsep.join(extra_jars) if extra_jars else "")
    run([os.path.join(JBR, "javac"), "--release", "11", "-encoding", "utf-8",
         "-cp", cp, "-d", classes_dir] + jf)
    run([os.path.join(JBR, "jar"), "cf", out_jar, "-C", classes_dir, "."])
    dex_dir = os.path.join(os.path.dirname(out_jar), "dex_" + os.path.basename(out_jar).replace(".jar", ""))
    os.makedirs(dex_dir, exist_ok=True)
    run([os.path.join(BT, "d8.bat"), "--lib", ANDROID_JAR, "--min-api", "24",
         "--output", dex_dir, out_jar] + extra_jars)
    return os.path.join(dex_dir, "classes.dex")


def ensure_keystore():
    if os.path.exists(KS):
        return
    run([os.path.join(JBR, "keytool"), "-genkeypair", "-v", "-keystore", KS, "-alias", "splauncher",
         "-keyalg", "RSA", "-keysize", "2048", "-validity", "10000",
         "-storepass", "android", "-keypass", "android",
         "-dname", "CN=SPLauncher, OU=SP, O=SP, L=SH, ST=SH, C=CN"])


def sign_and_zipalign(unsigned, final):
    aligned = final + ".aligned"
    run([os.path.join(BT, "zipalign.exe"), "-p", "-f", "4", unsigned, aligned])
    run([os.path.join(BT, "apksigner.bat"), "sign", "--ks", KS,
         "--ks-pass", "pass:android", "--key-pass", "pass:android",
         "--ks-key-alias", "splauncher", "--out", final, aligned])
    run([os.path.join(BT, "apksigner.bat"), "verify", "--print-certs", final], quiet=True)
    return final


def stage_payload(payload_path=None):
    assets = os.path.join(APP, "assets")
    os.makedirs(assets, exist_ok=True)
    dst = os.path.join(assets, "payload.default.json")
    if payload_path:
        with open(payload_path, "r", encoding="utf-8") as f:
            obj = json.load(f)
    else:
        src = DEFAULT_PAYLOAD_SRC
        if os.path.exists(src):
            s = open(src, encoding="utf-8").read()
            key = re.search(r'KEY_B64\s*=\s*"([^"]+)"', s).group(1)
            jws = re.search(r'JWS\s*=\s*"([^"]+)"', s).group(1)
            obj = {"ver": "53", "key_b64": key, "jws": jws}
        else:
            ex = os.path.join(APP, "assets", "payload.default.example.json")
            print("[!] 未找到本地授权机 payload，使用占位模板；请在应用内导入 payload.json")
            obj = json.load(open(ex, encoding="utf-8"))
    if "key_hex" in obj and "key_b64" not in obj:
        obj["key_b64"] = base64.b64encode(bytes.fromhex(obj["key_hex"])).decode()
    assert obj.get("key_b64") and obj.get("jws"), "payload 缺少 key_b64 或 jws"
    with open(dst, "w", encoding="utf-8") as f:
        json.dump(obj, f, ensure_ascii=False, separators=(",", ":"))
    print("[+] 已写入内置 payload:", dst, "ver=", obj.get("ver", "?"))
    return dst


def build_fake_play_template():
    payload_java = os.path.join(FAKE, "src", "com", "android", "vending", "Payload.java")
    if not os.path.exists(payload_java):
        shutil.copyfile(os.path.join(FAKE, "Payload.java.example"), payload_java)
        print("[!] 已用占位 Payload.java 编译模板；运行时请在应用内导入 payload.json")
    out = os.path.join(BUILD, "fake_play.apk")
    work = os.path.join(BUILD, "work_fake")
    if os.path.exists(work):
        shutil.rmtree(work)
    os.makedirs(work, exist_ok=True)
    classes = os.path.join(work, "classes")
    os.makedirs(classes, exist_ok=True)
    dex = compile_java([os.path.join(FAKE, "src")], None, classes,
                       os.path.join(work, "src.jar"))
    shell = os.path.join(work, "shell.apk")
    run([os.path.join(BT, "aapt2.exe"), "link", "-o", shell, "-I", ANDROID_JAR,
         "--manifest", os.path.join(FAKE, "AndroidManifest.xml"),
         "--min-sdk-version", "24", "--target-sdk-version", "36",
         "--version-code", "999999999"])
    with zipfile.ZipFile(shell, "a", compression=zipfile.ZIP_STORED) as z:
        z.write(dex, "classes.dex")
    sign_and_zipalign(shell, out)
    dest = os.path.join(APP, "assets", "fake_play.apk")
    shutil.copyfile(out, dest)
    print("[+] 假 Play 模板:", dest, f"({os.path.getsize(dest)} bytes)")
    return out


def build_main_app():
    work = os.path.join(BUILD, "work_app")
    if os.path.exists(work):
        shutil.rmtree(work)
    os.makedirs(work, exist_ok=True)
    res_zip = os.path.join(work, "res.zip")
    run([os.path.join(BT, "aapt2.exe"), "compile", "--dir", os.path.join(APP, "res"), "-o", res_zip])
    gen = os.path.join(work, "gen")
    os.makedirs(gen, exist_ok=True)
    shell = os.path.join(work, "shell.apk")
    run([os.path.join(BT, "aapt2.exe"), "link", "-o", shell, "-I", ANDROID_JAR,
         "--manifest", os.path.join(APP, "AndroidManifest.xml"),
         "--auto-add-overlay", "-R", res_zip, "--java", gen,
         "--min-sdk-version", "24", "--target-sdk-version", "36",
         "--version-code", "1", "--version-name", "1.0"])
    classes = os.path.join(work, "classes")
    os.makedirs(classes, exist_ok=True)
    for j in SHIZUKU_JARS:
        if not os.path.exists(j):
            raise FileNotFoundError("缺少 Shizuku 依赖 jar: " + j)
    dex = compile_java([os.path.join(APP, "src"), gen], None, classes,
                       os.path.join(work, "src.jar"), SHIZUKU_JARS)
    unsigned = os.path.join(work, "unsigned.apk")
    with zipfile.ZipFile(shell, "r") as zin, zipfile.ZipFile(unsigned, "w") as zout:
        for item in zin.infolist():
            data = zin.read(item.filename)
            if item.filename == "resources.arsc":
                zi = zipfile.ZipInfo(item.filename, date_time=item.date_time)
                zi.compress_type = zipfile.ZIP_STORED
                zi.external_attr = item.external_attr
                zout.writestr(zi, data)
            else:
                zout.writestr(item, data)
        zout.write(dex, "classes.dex", compress_type=zipfile.ZIP_STORED)
        assets_dir = os.path.join(APP, "assets")
        for name in sorted(os.listdir(assets_dir)):
            p = os.path.join(assets_dir, name)
            if os.path.isfile(p):
                zout.write(p, "assets/" + name, compress_type=zipfile.ZIP_STORED)
    final = os.path.join(BUILD, "SPLauncher.apk")
    sign_and_zipalign(unsigned, final)
    print("[+] 主应用:", final, f"({os.path.getsize(final)/1024:.0f} KB)")
    return final


def devices():
    out = run([ADB, "devices"], quiet=True)
    return [l.split()[0] for l in out.splitlines()[1:] if l.strip().endswith("device")]


def install(apk):
    ds = devices()
    if not ds:
        raise RuntimeError("没有已连接的 Android 设备")
    serial = ds[0]
    print("[+] 安装到:", serial)
    run([ADB, "-s", serial, "install", "-r", apk])
    run([ADB, "-s", serial, "shell", "am", "start", "-n", "com.sp.launcher/.MainActivity"])


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--payload", help="自定义内置默认 payload.json 路径")
    ap.add_argument("--install", action="store_true", help="构建后安装到设备")
    args = ap.parse_args()
    os.makedirs(BUILD, exist_ok=True)
    ensure_keystore()
    stage_payload(args.payload)
    build_fake_play_template()
    apk = build_main_app()
    if args.install:
        install(apk)
    print("\n完成。")


if __name__ == "__main__":
    main()
