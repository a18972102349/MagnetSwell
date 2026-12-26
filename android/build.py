"""Offline Android SDK build. Python 3.9+, Android SDK 35, Build Tools 35, JDK 17."""
from pathlib import Path
import os, secrets, subprocess, tempfile, zipfile, hashlib, shutil, sys

root=Path(__file__).resolve().parent
os.chdir(root)
win=sys.platform=="win32"
tools=root.parent/"android-tools"
local=(tools/"android-35/android.jar").exists()
jdk=next(tools.glob("jdk17*/bin"),None) if local else None
jdk=jdk or Path(os.environ["JAVA_HOME"])/"bin"
sdk=Path(os.environ.get("ANDROID_HOME",os.environ.get("ANDROID_SDK_ROOT",".")))
android=tools/"android-35/android.jar" if local else sdk/"platforms/android-35/android.jar"
bt=tools/"android-15" if local else sdk/"build-tools"/os.environ.get("BUILD_TOOLS","35.0.0")
java=jdk/("java.exe" if win else "java")
dest=root/"build"
dest.mkdir(exist_ok=True)
def run(*arg):
    subprocess.run([str(v) for v in arg],check=True)
aapt=bt/("aapt2.exe" if win else "aapt2")
align=bt/("zipalign.exe" if win else "zipalign")
key=root/"private"
key.mkdir(exist_ok=True)
ks=key/"android.p12"
pw=key/"password"
if not ks.exists():
    if pw.exists(): raise RuntimeError("Signing key is missing. Restore it before building.")
    pw.write_text(secrets.token_urlsafe(40),encoding="ascii")
    run(jdk/("keytool.exe" if win else "keytool"),"-genkeypair","-keystore",ks,"-storetype","PKCS12",
        "-alias","swell","-dname","CN=MagnetSwell Android","-validity","10950","-keyalg","RSA","-keysize","3072",
        "-storepass:file",pw,"-noprompt")
with tempfile.TemporaryDirectory(dir=dest) as tmp:
    t=Path(tmp)
    gen=t/"gen";comp=t/"classes";dex=t/"dex"
    for d in (gen,comp,dex):d.mkdir()
    print("Resources",flush=True)
    run(aapt,"compile","--dir","res","-o",t/"res.zip")
    run(aapt,"link","--manifest","AndroidManifest.xml","--java",gen,"-I",android,"-A","assets","-o",t/"base.apk",t/"res.zip")
    print("Java",flush=True)
    lib=root/"lib/libtorrent4j.jar"
    run(jdk/("javac.exe" if win else "javac"),"--release","8","-encoding","UTF-8","-cp",os.pathsep.join(map(str,[android,lib])),
        "-d",comp,*gen.rglob("*.java"),*Path("src").rglob("*.java"))
    with zipfile.ZipFile(t/"app.jar","w") as code:
        for path in comp.rglob("*.class"):code.write(path,path.relative_to(comp).as_posix())
    print("DEX",flush=True)
    run(java,"-Xmx1600m","-cp",bt/"lib/d8.jar","com.android.tools.r8.D8","--min-api","28","--release",
        "--lib",android,"--output",dex,t/"app.jar",lib)
    with zipfile.ZipFile(t/"base.apk","a") as apk:
        for path in dex.glob("*.dex"):apk.write(path,path.name,zipfile.ZIP_DEFLATED)
        for jar in sorted(Path("lib").glob("libtorrent4j-android-*.jar")):
            with zipfile.ZipFile(jar) as native:
                for name in native.namelist():
                    if name.startswith("lib/") and name.endswith(".so"):
                        apk.writestr(name,native.read(name),zipfile.ZIP_DEFLATED)
        for abi in ["arm64-v8a","armeabi-v7a","x86_64"]:
            assert apk.getinfo("lib/"+abi+"/libtorrent4j.so").file_size>100000
        assert apk.read("assets/NOTICE.txt")==Path("assets/NOTICE.txt").read_bytes()
        assert apk.getinfo("classes.dex").file_size>0
    run(align,"-f","-p","4",t/"base.apk",t/"aligned.apk")
    sign=[java,"-jar",bt/"lib/apksigner.jar"]
    out=dest/"MagnetSwell-2.0.0-Android.apk"
    run(*sign,"sign","--ks",ks,"--ks-key-alias","swell","--ks-pass","file:"+str(pw),
        "--min-sdk-version","26","--v2-signing-enabled","true","--v3-signing-enabled","true",
        "--v4-signing-enabled","false","--out",out,t/"aligned.apk")
    run(*sign,"verify","--min-sdk-version","26","--verbose","--print-certs",out)
    run(align,"-c","-p","4",out)
    print(out,hashlib.sha256(out.read_bytes()).hexdigest())
