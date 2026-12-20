#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""LAN upload page for test videos: saves into corpus/raw/<folder>/ (git-ignored). No login, so use it on a LAN only.

usage: python3 tools/upload_server.py     (takes the first free port in 6700-6767)

Files arrive in 8 MB chunks appended to a hidden .part file, so a dropped connection resumes where it stopped.
"""
import json, re, socket, threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

ROOT = Path(__file__).resolve().parent.parent / "corpus" / "raw"
APK = ROOT.parent.parent / "app/build/outputs/apk/release/app-release.apk"
MAX_CHUNK = 16 << 20
LOCK = threading.Lock()
PAGE = """<!DOCTYPE html><html lang="en"><meta charset="utf-8"><meta name="viewport" content="width=device-width">
<title>Upload videos</title><style>body{font:18px sans-serif;max-width:600px;margin:24px auto;padding:0 16px}
input,button,textarea{font:inherit;width:100%;box-sizing:border-box;padding:12px;margin:6px 0 18px}progress{width:100%}
.f{margin:14px 0;overflow-wrap:anywhere}</style><p><a href="/app.apk" download="OpenDryFire.apk">Download the newest app (release APK)</a></p><h1>Upload videos</h1>
<label>Folder<input id="dir" value="vid6"></label>
<label>Notes (real shots, light, distance…)<textarea id="notes" rows="3"></textarea></label>
<label>Files (choose several, or add more at any time)<input id="files" type="file" multiple></label>
<button id="go">Upload</button><p>Keep this page open and the screen on until it says Done: all files saved.</p><h2 id="sum"></h2><div id="list"></div>
<script>
const $=i=>document.getElementById(i), C=8*1024*1024, PARALLEL=4, sleep=t=>new Promise(r=>setTimeout(r,t));
function send(url,body,onp){return new Promise((ok,no)=>{const x=new XMLHttpRequest();x.open('POST',url);x.timeout=120000;
 x.upload.onprogress=e=>onp&&onp(e.loaded);x.onload=()=>{try{ok(JSON.parse(x.responseText))}catch(e){no(e)}};
 x.onerror=x.ontimeout=()=>no(new Error('connection lost'));x.send(body)})}
const items=[];let running=0;
async function up(it){const {f,dir,say,p}=it;
 const q=o=>'/chunk?'+new URLSearchParams({dir,name:f.name,size:f.size,id:f.lastModified,offset:o});
 let off=-1,fails=0;say('starting');
 while(true){try{const r=await send(q(off),off<0?null:f.slice(off,off+C),n=>{if(off>=0)p.value=off+n});
   if(r.error){say('ERROR: '+r.error);return false}
   fails=0;off=r.have;p.value=off;say(Math.floor(100*off/(f.size||1))+' %');if(r.done){say('Done, saved as '+dir+'/'+r.done);return true}
  }catch(e){if(++fails>60){say('ERROR: gave up, press Upload to resume');return false}say('connection lost, retrying…');off=-1;await sleep(3000)}}}
function summary(){const n=s=>items.filter(i=>i.state===s).length,w=n('waiting')+n('queued')+n('active'),bad=n('failed');
 $('sum').textContent=!items.length?'':w?n('done')+' of '+items.length+' files done':bad?bad+' failed, press Upload to try again':'Done: all '+items.length+' files saved'}
async function worker(){running++;let it;
 while(it=items.find(i=>i.state==='queued')){it.state='active';summary();it.state=await up(it)?'done':'failed';summary()}
 running--}
$('files').onchange=()=>{for(const f of $('files').files){
  const d=document.createElement('div'),t=document.createElement('div'),p=document.createElement('progress');
  d.className='f';p.max=f.size||1;p.value=0;d.append(t,p);$('list').append(d);
  const it={f,p,state:'waiting',say:s=>t.textContent=f.name+': '+s};it.say('waiting, press Upload');items.push(it)}
 $('files').value='';summary()};
$('go').onclick=async()=>{const dir=$('dir').value.trim(),n=$('notes').value.trim();let any=false;
 for(const i of items)if(i.state==='waiting'||i.state==='failed'){i.dir=dir;i.state='queued';i.say('queued');any=true}
 if(!any&&!n){alert('Choose files first');return}
 summary();while(running<PARALLEL&&items.filter(i=>i.state==='queued').length)worker();
 if(n){$('notes').value='';try{const r=await send('/notes?'+new URLSearchParams({dir}),n);if(r.error)throw new Error(r.error)}
  catch(e){$('notes').value=n;alert('Notes not saved: '+e.message)}}};
</script></html>""".encode()


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    timeout = 120

    def reply(self, body, ctype="application/json", code=200):
        data = body if isinstance(body, bytes) else json.dumps(body).encode()
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        if self.path == "/":
            self.reply(PAGE, "text/html; charset=utf-8")
        elif self.path == "/app.apk" and APK.exists():
            self.reply(APK.read_bytes(), "application/vnd.android.package-archive")
        else:
            self.reply({"error": "not found"}, code=404)

    def do_POST(self):
        length = int(self.headers.get("Content-Length") or 0)
        if length > MAX_CHUNK:
            self.close_connection = True
            return self.reply({"error": "chunk too large"}, code=413)
        body = self.rfile.read(length)
        if len(body) != length:  # connection dropped: the client resumes
            self.close_connection = True
            return
        url = urlsplit(self.path)
        q = {k: v[0] for k, v in parse_qs(url.query).items()}
        try:
            folder = q.get("dir", "")
            if not re.fullmatch(r"[A-Za-z0-9_-]+", folder):
                raise ValueError("folder: use only letters, digits, - and _")
            target = ROOT / folder
            target.mkdir(parents=True, exist_ok=True)
            with LOCK:
                if url.path == "/chunk":
                    self.reply(self.chunk(target, q, body))
                elif url.path == "/notes":
                    with open(target / "notes.txt", "a", encoding="utf-8") as f:
                        f.write(body.decode("utf-8") + "\n")
                    self.reply({"done": "notes.txt"})
                else:
                    self.reply({"error": "not found"}, code=404)
        except (ValueError, KeyError, OSError) as e:
            self.reply({"error": str(e)}, code=400)

    @staticmethod
    def chunk(target, q, body):
        name = re.sub(r"[^\w.() -]", "_", q["name"]).lstrip(".") or "file"
        size, offset, stamp = int(q["size"]), int(q["offset"]), int(q["id"])
        final, part = target / name, target / f".{name}.{size}.{stamp}.part"
        if final.exists() and not part.exists():
            if final.stat().st_size == size:
                return {"have": size, "done": name}
            raise ValueError("a different file with this name is already in the folder")
        have = part.stat().st_size if part.exists() else 0
        if offset == have and have + len(body) <= size:  # otherwise just tell the client where to continue
            with open(part, "ab") as f:
                f.write(body)
            have += len(body)
        if have == size:
            if size == 0:
                part.touch()
            if final.exists():
                raise ValueError("a different file with this name is already in the folder")
            part.rename(final)
            print(f"saved {final} ({size / 1e6:.1f} MB)", flush=True)
            return {"have": size, "done": name}
        return {"have": have}

    def log_message(self, *args):
        pass


class Server(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True


def lan_ip():
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
        s.connect(("192.168.1.1", 9))  # UDP connect sends nothing; it only picks the LAN interface
        return s.getsockname()[0]


if __name__ == "__main__":
    for port in range(6700, 6768):
        try:
            server = Server(("0.0.0.0", port), Handler)
            break
        except OSError:
            continue
    else:
        raise SystemExit("no free port in 6700-6767")
    print(f"open http://{lan_ip()}:{port}/  (saving to {ROOT})", flush=True)
    server.serve_forever()
