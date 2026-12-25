"""Build a Windows x64 executable from the app/ folder."""
import math,os,sys,subprocess,zlib,struct
from pathlib import Path
root=Path(__file__).resolve().parent
os.chdir(root)
def chunk(tag,data):
    return struct.pack('>I',len(data))+tag+data+struct.pack('>I',zlib.crc32(tag+data))
def art(n):
    points=[]
    for y in (10,21):
        for i in range(61):
            t=i/60
            x=9+15*t
            v=y+12*(1-3*t*t+2*t*t*t)
            points.extend([(x,v),(48-x,v)])
    buf=bytearray()
    for row in range(n):
        buf.append(0)
        for col in range(n):
            x,y=(col+.5)*48/n,(row+.5)*48/n
            alpha=min(1,max(0,.5+(14-math.hypot(max(0,abs(x-24)-10),max(0,abs(y-24)-10)))*n/48))
            fg=min(1,max(0,.5+(2.5-min(math.hypot(x-u,y-v) for u,v in points))*n/48))
            buf.extend([round(a*(1-fg)+b*fg) for a,b in zip((47,221,191),(11,42,54))]+[round(255*alpha)])
    return b'\x89PNG\r\n\x1a\n'+chunk(b'IHDR',struct.pack('>IIBBBBB',n,n,8,6,0,0,0))+chunk(b'IDAT',zlib.compress(buf))+chunk(b'IEND',b'')
sizes=[16,32,48,64,128,256]
offset=6+16*len(sizes)
header=struct.pack('<HHH',0,1,len(sizes))
body=b''
for n in sizes:
    data=art(n)
    header+=struct.pack('<BBBBHHII',n%256,n%256,0,0,1,32,len(data),offset+len(body))
    body+=data
Path('build').mkdir(exist_ok=True)
Path('build/swell.ico').write_bytes(header+body)
from desktop.build_shell import build_desktop
shell=build_desktop()
args=[sys.executable,'-m','PyInstaller','--noconfirm','--onefile','--windowed','--noupx',
      '--name','MagnetSwell','--distpath','dist','--workpath','build/temp','--specpath','build',
      '--icon',str(root/'build/swell.ico'),'--version-file',str(root/'desktop/version.txt')]
for fname in ('index.html','app.js','style.css','logo.svg'):
    args+=['--add-data',str(root/'app'/fname)+';.']
args+=['--add-data',str(root/'build'/'THIRD_PARTY.txt')+';.']
for name in ('MagnetSwell.Desktop.exe','Microsoft.Web.WebView2.WinForms.dll',
             'Microsoft.Web.WebView2.Core.dll','WebView2Loader.dll'):
    args+=['--add-data',str(shell/name)+';desktop']
subprocess.run(args+[str(root/'app/server.py')],check=True)
