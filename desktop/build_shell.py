"""Compile the desktop shell with Windows' .NET Framework 4.x C# compiler."""
from pathlib import Path
import os,subprocess,hashlib
from zipfile import ZipFile
from urllib.request import urlopen

PACKAGE='1.0.4402.50'
LINK=f'https://api.nuget.org/v3-flatcontainer/microsoft.web.webview2/{PACKAGE}/microsoft.web.webview2.{PACKAGE}.nupkg'
DIGEST='ce932a5fc2e49a050839434eec3d31f8ff0b7cb8e2ffcc79cb541b256f4b1f2b'
ROOT=Path(__file__).resolve().parents[1]

def build_desktop():
    archive=ROOT/'webview2.nupkg'
    if not archive.is_file():
        with urlopen(LINK,timeout=70) as src:
            archive.write_bytes(src.read(15<<20))
    if hashlib.sha256(archive.read_bytes()).hexdigest()!=DIGEST:
        raise RuntimeError('Check WebView2 NuGet SDK package version and file integrity')
    dst=ROOT/'build/desktop'
    dst.mkdir(parents=True,exist_ok=True)
    libs=['Microsoft.Web.WebView2.Core.dll','Microsoft.Web.WebView2.WinForms.dll']
    with ZipFile(archive) as z:
        for dll in libs:
            (dst/dll).write_bytes(z.read('lib/net462/'+dll))
        (dst/'WebView2Loader.dll').write_bytes(z.read('runtimes/win-x64/native/WebView2Loader.dll'))
        licenses=(ROOT/'app/THIRD_PARTY.txt').read_text('utf-8')+'\n\nMicrosoft.Web.WebView2 '+PACKAGE+'\n'
        for name in ('LICENSE.txt','NOTICE.txt'):
            licenses+='\n'+z.read(name).decode('utf-8-sig')+'\n'
    (ROOT/'build/THIRD_PARTY.txt').write_text(licenses,'utf-8')
    compiler=Path(os.environ['WINDIR'])/'Microsoft.NET/Framework64/v4.0.30319/csc.exe'
    subprocess.run([str(compiler),'/nologo','/target:winexe','/platform:x64','/codepage:65001','/optimize+',
                    '/win32icon:'+str(ROOT/'build/swell.ico'),'/win32manifest:'+str(ROOT/'desktop/app.manifest'),
                    '/out:'+str(dst/'MagnetSwell.Desktop.exe'),'/reference:System.Drawing.dll',
                    '/reference:System.Windows.Forms.dll',*['/reference:'+str(dst/name) for name in libs],
                    str(ROOT/'desktop/Shell.cs'),str(ROOT/'desktop/Yuhua.cs')],check=True,cwd=dst)
    return dst

if __name__=='__main__':
    build_desktop()
