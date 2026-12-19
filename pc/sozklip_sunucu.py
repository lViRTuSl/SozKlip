"""SözKlip Sunucu - bilgisayarı telefondan yöneten servis (Windows).

Kurulum (bir kez, yönetici olarak):  SozKlipSunucu.exe   -> kendini kurar, Windows ile açılır.
Modlar:
  --server   : SYSTEM olarak açılışta başlar; ağ (8765/TCP, 8766/UDP), eşleştirme, komut, dosya, güç.
  --desktop  : her kullanıcı oturumunda başlar (127.0.0.1:8767); ekran görüntüsü, program açma,
               ComfyUI / LM Studio / model indirme gibi masaüstü işleri.
  --uninstall: kaldırır.
Erişim: kullanıcı kararıyla kısıtlama yok; porta gelen her isteğe cevap verir. Tüm işler kayda geçer.
"""
import ctypes, csv, io, json, os, secrets, shutil, socket, subprocess, sys, threading, time, urllib.parse, urllib.request, zipfile
from http.server import ThreadingHTTPServer, BaseHTTPRequestHandler
from pathlib import Path

VERSION = "0.2.0"
PORT, UDP_PORT, AGENT_PORT = 8765, 8766, 8767
COMFY, LMS = "http://127.0.0.1:8188", "http://127.0.0.1:1234"
DATA = Path(os.environ.get("ProgramData", "C:/ProgramData")) / "SozKlip"
EXE = Path(sys.executable if getattr(sys, "frozen", False) else __file__).resolve()
NOWIN = getattr(subprocess, "CREATE_NO_WINDOW", 0)
HF = "https://huggingface.co/"
MODELS = [  # (klasör, dosya, adres, grup) - SözKlip'in kullandığı sabit liste
    ("unet", "flux1-schnell-Q4_K_S.gguf", HF + "city96/FLUX.1-schnell-gguf/resolve/main/flux1-schnell-Q4_K_S.gguf", "image"),
    ("text_encoders", "t5xxl_fp8_e4m3fn.safetensors", HF + "comfyanonymous/flux_text_encoders/resolve/main/t5xxl_fp8_e4m3fn.safetensors", "image"),
    ("text_encoders", "clip_l.safetensors", HF + "comfyanonymous/flux_text_encoders/resolve/main/clip_l.safetensors", "image"),
    ("vae", "ae.safetensors", HF + "black-forest-labs/FLUX.1-schnell/resolve/main/ae.safetensors", "image"),
    ("diffusion_models", "wan2.1_t2v_1.3B_fp16.safetensors", HF + "Comfy-Org/Wan_2.1_ComfyUI_repackaged/resolve/main/split_files/diffusion_models/wan2.1_t2v_1.3B_fp16.safetensors", "video"),
    ("text_encoders", "umt5_xxl_fp8_e4m3fn_scaled.safetensors", HF + "Comfy-Org/Wan_2.1_ComfyUI_repackaged/resolve/main/split_files/text_encoders/umt5_xxl_fp8_e4m3fn_scaled.safetensors", "video"),
    ("vae", "wan_2.1_vae.safetensors", HF + "Comfy-Org/Wan_2.1_ComfyUI_repackaged/resolve/main/split_files/vae/wan_2.1_vae.safetensors", "video"),
]
GGUF_ZIP = "https://github.com/city96/ComfyUI-GGUF/archive/refs/heads/main.zip"


if sys.stdout is None or sys.stderr is None:  # --noconsole derlemede print/traceback takılmasın
    try:
        DATA.mkdir(parents=True, exist_ok=True)
        _f = open(DATA / ("stderr_%s.txt" % ("server" if "--server" in sys.argv else "desktop" if "--desktop" in sys.argv else "setup")), "a", encoding="utf-8", buffering=1)
        sys.stdout = sys.stdout or _f; sys.stderr = sys.stderr or _f
    except Exception:
        sys.stdout = sys.stderr = open(os.devnull, "w")


class Srv(ThreadingHTTPServer):
    allow_reuse_address = False  # Windows'ta aynı porta ikinci kopya bağlanmasın
    daemon_threads = True

    def server_bind(self):
        if hasattr(socket, "SO_EXCLUSIVEADDRUSE"):
            self.socket.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
        super().server_bind()


def log(msg):
    try:
        DATA.mkdir(parents=True, exist_ok=True)
        with open(DATA / "kayit.txt", "a", encoding="utf-8") as f:
            f.write(time.strftime("%Y-%m-%d %H:%M:%S ") + msg + "\n")
    except Exception:
        pass


def jload(p, default):
    try:
        return json.loads(Path(p).read_text("utf-8"))
    except Exception:
        return default


def jsave(p, obj):
    Path(p).parent.mkdir(parents=True, exist_ok=True)
    Path(p).write_text(json.dumps(obj, ensure_ascii=False, indent=1), "utf-8")


def msgbox(text, title="SözKlip Sunucu"):
    try:
        ctypes.windll.user32.MessageBoxW(0, text, title, 0x40 | 0x40000)
    except Exception:
        print(text)


def up(url, t=2):
    try:
        with urllib.request.urlopen(url, timeout=t) as r:
            return r.status == 200
    except Exception:
        return False


def http_json(url, data=None, timeout=30, headers=None):
    req = urllib.request.Request(url, data=None if data is None else json.dumps(data).encode(),
                                 method="GET" if data is None else "POST",
                                 headers={"Content-Type": "application/json", **(headers or {})})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return json.loads(r.read() or b"{}")


# ---------------------------------------------------------------- ortak HTTP tabanı
class Base(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    timeout = 60

    def log_message(self, *a):
        pass

    def body(self):
        n = int(self.headers.get("Content-Length", 0) or 0)
        return self.rfile.read(n) if n else b""

    def jbody(self):
        b = self.body()
        return json.loads(b) if b else {}

    def send(self, data: bytes, code=200, ct="application/json", extra=None):
        self.send_response(code)
        self.send_header("Content-Type", ct)
        self.send_header("Content-Length", str(len(data)))
        for k, v in (extra or {}).items():
            self.send_header(k, v)
        self.end_headers()
        self.wfile.write(data)

    def send_json(self, obj, code=200):
        self.send(json.dumps(obj, ensure_ascii=False).encode(), code)

    def q(self):
        return {k: v[0] for k, v in urllib.parse.parse_qs(urllib.parse.urlparse(self.path).query).items()}

    def route_path(self):
        return urllib.parse.urlparse(self.path).path

    def do_GET(self):
        self.safe()

    def do_POST(self):
        self.safe()

    def safe(self):
        try:
            self.handle_req()
        except Exception as e:
            try:
                self.send_json({"error": str(e)}, 500)
            except Exception:
                pass


def run_ps(cmd, cwd=None, timeout=120):
    r = subprocess.run(["powershell", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-Command", cmd],
                       cwd=cwd or None, capture_output=True, timeout=timeout, creationflags=NOWIN)
    dec = lambda b: b.decode("utf-8", "replace") if b else ""
    return {"code": r.returncode, "out": dec(r.stdout)[-200000:], "err": dec(r.stderr)[-50000:]}


# ================================================================ MASAÜSTÜ YARDIMCISI (kullanıcı oturumu)
dstate = {"busy": False, "step": "", "downloads": {}, "errors": []}
comfy_proc = None


def dcfg():
    return jload(Path.home() / ".sozklip.json", {})


_comfy_cache = {"t": 0, "v": None}


def find_comfy():
    if time.time() - _comfy_cache["t"] < 120:
        return _comfy_cache["v"]
    v = _find_comfy(); _comfy_cache.update(t=time.time(), v=v); return v


def _find_comfy():
    p = dcfg().get("comfy_dir")
    if p and (Path(p) / "main.py").exists():
        return Path(p)
    home = Path.home()
    roots = [home, home / "Desktop", home / "Downloads", home / "Documents", home / "OneDrive" / "Desktop"] + [Path(f"{d}:/") for d in "CDEF"]
    for r in roots:
        if not r.exists():
            continue
        for depth in (("", "*/") if len(str(r)) <= 3 else ("", "*/", "*/*/")):
            try:
                for m in r.glob(depth + "ComfyUI/main.py"):
                    c = dcfg(); c["comfy_dir"] = str(m.parent); jsave(Path.home() / ".sozklip.json", c)
                    return m.parent
            except OSError:
                pass
    return None


def emb_python(cdir):
    e = cdir.parent / "python_embeded" / "python.exe"
    if e.exists():
        return str(e)
    v = cdir / ".venv" / "Scripts" / "python.exe"
    return str(v) if v.exists() else (shutil.which("python") or "python")


def start_comfy():
    global comfy_proc
    if up(COMFY + "/system_stats"):
        return True
    cdir = find_comfy()
    if not cdir:
        dstate["errors"].append("ComfyUI bulunamadı (ComfyUI portable kurun).")
        return False
    args = [emb_python(cdir), "-s", str(cdir / "main.py"), "--port", "8188"]
    if (cdir.parent / "python_embeded").exists():
        args.append("--windows-standalone-build")
    log("ComfyUI başlatılıyor " + str(cdir))
    comfy_proc = subprocess.Popen(args, cwd=str(cdir.parent), creationflags=getattr(subprocess, "CREATE_NEW_CONSOLE", 0))
    for _ in range(120):
        if up(COMFY + "/system_stats"):
            return True
        time.sleep(2)
    return False


def lms_exe():
    w = shutil.which("lms")
    if w:
        return w
    for p in [Path.home() / ".lmstudio" / "bin" / "lms.exe", Path.home() / ".cache" / "lm-studio" / "bin" / "lms.exe"]:
        if p.exists():
            return str(p)
    return None


def start_lms():
    if up(LMS + "/v1/models"):
        return True
    exe = lms_exe()
    if not exe:
        dstate["errors"].append("LM Studio bulunamadı; LM Studio'da Developer > Start Server'a basın.")
        return False
    subprocess.run([exe, "server", "start"], capture_output=True, timeout=90, creationflags=NOWIN)
    return up(LMS + "/v1/models")


def download(url, dest: Path):
    dest.parent.mkdir(parents=True, exist_ok=True)
    part = dest.with_name(dest.name + ".part")
    d = dstate["downloads"].setdefault(dest.name, {"done": 0, "total": 0, "status": "bekliyor"})
    for attempt in range(12):
        try:
            have = part.stat().st_size if part.exists() else 0
            req = urllib.request.Request(url, headers={"User-Agent": "SozKlip", **({"Range": f"bytes={have}-"} if have else {})})
            with urllib.request.urlopen(req, timeout=60) as r:
                if r.status != 206:
                    have = 0
                total = have + int(r.headers.get("Content-Length", 0) or 0)
                d.update(total=total, status="iniyor")
                with open(part, "ab" if have else "wb") as f:
                    while True:
                        b = r.read(1 << 20)
                        if not b:
                            break
                        f.write(b); have += len(b); d["done"] = have
            if total and have < total:
                raise IOError("eksik indirme")
            part.replace(dest); d["status"] = "tamam"; log("indirildi " + dest.name)
            return True
        except Exception as e:
            d["status"] = f"yeniden deneniyor: {e}"
            time.sleep(min(60, 5 * (attempt + 1)))
    d["status"] = "hata"
    return False


def ensure_gguf(cdir):
    node = cdir / "custom_nodes" / "ComfyUI-GGUF"
    if node.exists():
        return False
    dstate["step"] = "ComfyUI-GGUF kuruluyor"
    z = cdir / "custom_nodes" / "_gguf.zip"
    download(GGUF_ZIP, z)
    with zipfile.ZipFile(z) as f:
        f.extractall(cdir / "custom_nodes")
    z.unlink(missing_ok=True)
    (cdir / "custom_nodes" / "ComfyUI-GGUF-main").rename(node)
    subprocess.run([emb_python(cdir), "-s", "-m", "pip", "install", "gguf"], capture_output=True, timeout=900, creationflags=NOWIN)
    return True


def missing(cdir, video):
    if not cdir:
        return []
    return [m for m in MODELS if (video or m[3] == "image") and not (cdir / "models" / m[0] / m[1]).exists()]


def setup(video):
    global comfy_proc
    if dstate["busy"]:
        return
    dstate.update(busy=True, errors=[])
    try:
        cdir = find_comfy()
        if not cdir:
            dstate["errors"].append("ComfyUI bulunamadı. ComfyUI portable'ı indirip açın, sonra tekrar deneyin.")
            return
        new_node = ensure_gguf(cdir)
        for sub, name, url, _ in missing(cdir, video):
            dstate["step"] = "İndiriliyor: " + name
            download(url, cdir / "models" / sub / name)
        if new_node and up(COMFY + "/system_stats"):
            if comfy_proc:
                comfy_proc.terminate(); comfy_proc = None; time.sleep(4)
            else:
                dstate["errors"].append("Yeni düğüm kuruldu: açık olan ComfyUI'yi kapatın, otomatik yeniden açılır.")
        dstate["step"] = "Servisler başlatılıyor"
        start_comfy(); start_lms()
        dstate["step"] = "Hazır"
    except Exception as e:
        dstate["errors"].append(str(e))
    finally:
        dstate["busy"] = False


def sozklip_status():
    cdir = find_comfy()
    return {"comfy": {"dir": str(cdir) if cdir else None, "running": up(COMFY + "/system_stats"),
                      "gguf_node": bool(cdir and (cdir / "custom_nodes" / "ComfyUI-GGUF").exists())},
            "lmstudio": {"running": up(LMS + "/v1/models"), "cli": bool(lms_exe())},
            "missing_image": [m[1] for m in missing(cdir, False)],
            "missing_video": [m[1] for m in missing(cdir, True) if m[3] == "video"],
            "busy": dstate["busy"], "step": dstate["step"], "downloads": dstate["downloads"], "errors": dstate["errors"][-5:],
            "user": os.environ.get("USERNAME", "")}


def screenshot_png():
    from PIL import ImageGrab
    img = ImageGrab.grab(all_screens=True)
    if img.width > 1920:
        img = img.resize((1920, int(img.height * 1920 / img.width)))
    b = io.BytesIO(); img.save(b, "PNG", optimize=True)
    return b.getvalue()


class Agent(Base):
    def handle_req(self):
        if self.headers.get("X-Local") != jload(DATA / "local.json", {}).get("secret", "-"):
            return self.send_json({"error": "yetkisiz"}, 403)
        p = self.route_path()
        if p == "/ping":
            return self.send_json({"ok": True})
        if p == "/status":
            return self.send_json(sozklip_status())
        if p == "/setup":
            threading.Thread(target=setup, args=(self.q().get("video") == "1",), daemon=True).start()
            return self.send_json({"ok": True})
        if p == "/start":
            threading.Thread(target=lambda: (start_comfy(), start_lms()), daemon=True).start()
            return self.send_json({"ok": True})
        if p == "/screen":
            return self.send(screenshot_png(), ct="image/png")
        if p == "/cmd":
            j = self.jbody()
            return self.send_json(run_ps(j.get("cmd", ""), j.get("cwd"), int(j.get("timeout", 120))))
        if p == "/launch":
            j = self.jbody()
            subprocess.Popen([j["path"]] + list(j.get("args", [])), cwd=j.get("cwd") or None)
            return self.send_json({"ok": True})
        if p == "/show":
            threading.Thread(target=msgbox, args=(self.jbody().get("text", ""),), daemon=True).start()
            return self.send_json({"ok": True})
        if p == "/power":
            a = self.jbody().get("action")
            if a == "lock":
                ctypes.windll.user32.LockWorkStation()
            elif a == "logoff":
                subprocess.Popen(["shutdown", "/l"], creationflags=NOWIN)
            return self.send_json({"ok": True})
        self.send_json({"error": "bilinmeyen"}, 404)


def run_desktop():
    log("masaüstü yardımcısı başladı: " + os.environ.get("USERNAME", ""))
    threading.Thread(target=lambda: (time.sleep(20), start_comfy() if dcfg().get("autostart", True) and missing(find_comfy(), False) == [] else None), daemon=True).start()
    while True:
        try:
            Srv(("127.0.0.1", AGENT_PORT), Agent).serve_forever()
        except Exception as e:
            log("yardımcı hata: " + str(e)); time.sleep(5)


# ================================================================ SUNUCU (SYSTEM)
def agent(path, data=None, timeout=120, raw=False):
    sec = jload(DATA / "local.json", {}).get("secret", "")
    req = urllib.request.Request(f"http://127.0.0.1:{AGENT_PORT}{path}", data=None if data is None else json.dumps(data).encode(),
                                 method="GET" if data is None else "POST", headers={"X-Local": sec, "Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        b = r.read()
        return b if raw else json.loads(b or b"{}")


_agent = {"up": False}


def agent_watch():
    while True:
        try:
            agent("/ping", timeout=3); _agent["up"] = True
        except Exception:
            _agent["up"] = False
        time.sleep(5)


def agent_up():
    return _agent["up"]


class Server(Base):
    def proxy(self, base, path):
        body = self.body() if self.command == "POST" else None
        req = urllib.request.Request(base + path, data=body, method=self.command,
                                     headers={"Content-Type": self.headers.get("Content-Type", "application/json")})
        try:
            with urllib.request.urlopen(req, timeout=900) as r:
                return self.send(r.read(), r.status, r.headers.get("Content-Type", "application/octet-stream"))
        except urllib.error.HTTPError as e:
            return self.send(e.read(), e.code)
        except Exception as e:
            return self.send_json({"error": f"servis kapalı: {e}"}, 502)

    def handle_req(self):
        p = self.route_path()
        if p in ("/", "/durum"):
            t = f"SozKlip Sunucu {VERSION} calisiyor\nBilgisayar: {socket.gethostname()}\nMasaustu yardimcisi: {'acik' if agent_up() else 'kapali'}\nSizin adresiniz: {self.client_address[0]}\n"
            return self.send(t.encode(), ct="text/plain; charset=utf-8")
        if p == "/hello":
            return self.send_json({"app": "SozKlip", "version": VERSION, "name": socket.gethostname(), "desktop": agent_up()})

        if p not in ("/sozklip/status", "/proc") and not p.startswith(("/comfy/", "/llm/", "/fs/list")):
            log(f"{self.client_address[0]} {self.command} {self.path[:200]}")

        if p.startswith("/comfy/"):
            return self.proxy(COMFY, self.path[6:])
        if p.startswith("/llm/"):
            return self.proxy(LMS, self.path[4:])
        if p == "/sozklip/status":
            st = agent("/status") if agent_up() else {"error": "oturum açık değil"}
            st["desktop"] = "error" not in st
            return self.send_json(st)
        if p in ("/sozklip/setup", "/sozklip/start"):
            return self.send_json(agent(p.replace("/sozklip", "") + ("?video=1" if self.q().get("video") == "1" else ""), {}))
        if p == "/screen":
            return self.send(agent("/screen", timeout=30, raw=True), ct="image/png")
        if p == "/cmd":
            j = self.jbody()
            if j.get("as") != "system" and agent_up():
                return self.send_json(agent("/cmd", j, timeout=int(j.get("timeout", 120)) + 10))
            return self.send_json(run_ps(j.get("cmd", ""), j.get("cwd"), int(j.get("timeout", 120))))
        if p == "/launch":
            return self.send_json(agent("/launch", self.jbody()))
        if p == "/proc":
            out = subprocess.run(["tasklist", "/fo", "csv", "/nh"], capture_output=True, creationflags=NOWIN).stdout.decode("utf-8", "replace")
            rows = [{"name": r[0], "pid": int(r[1]), "mem": r[4]} for r in csv.reader(io.StringIO(out)) if len(r) >= 5 and r[1].isdigit()]
            return self.send_json(sorted(rows, key=lambda r: r["name"].lower()))
        if p == "/proc/kill":
            pid = int(self.jbody()["pid"])
            r = subprocess.run(["taskkill", "/PID", str(pid), "/F", "/T"], capture_output=True, creationflags=NOWIN)
            return self.send_json({"code": r.returncode})
        if p == "/power":
            a = self.jbody().get("action")
            if a in ("lock", "logoff"):
                return self.send_json(agent("/power", {"action": a}))
            cmd = {"restart": ["shutdown", "/r", "/t", "5"], "shutdown": ["shutdown", "/s", "/t", "5"],
                   "sleep": ["rundll32.exe", "powrprof.dll,SetSuspendState", "0,1,0"], "cancel": ["shutdown", "/a"]}.get(a)
            if not cmd:
                return self.send_json({"error": "bilinmeyen işlem"}, 400)
            subprocess.Popen(cmd, creationflags=NOWIN)
            return self.send_json({"ok": True})
        if p == "/fs/list":
            path = self.q().get("path") or ""
            if not path:
                drives = [f"{d}:\\" for d in "ABCDEFGHIJKLMNOPQRSTUVWXYZ" if os.path.exists(f"{d}:\\")]
                return self.send_json({"path": "", "items": [{"name": d, "dir": True, "size": 0, "mtime": 0} for d in drives]})
            items = []
            with os.scandir(path) as it:
                for e in it:
                    try:
                        st = e.stat()
                        items.append({"name": e.name, "dir": e.is_dir(), "size": 0 if e.is_dir() else st.st_size, "mtime": int(st.st_mtime)})
                    except OSError:
                        pass
            items.sort(key=lambda x: (not x["dir"], x["name"].lower()))
            return self.send_json({"path": path, "items": items})
        if p == "/fs/get":
            f = Path(self.q()["path"])
            data = f.read_bytes()
            return self.send(data, ct="application/octet-stream",
                             extra={"Content-Disposition": "attachment; filename*=UTF-8''" + urllib.parse.quote(f.name)})
        if p == "/fs/put":
            f = Path(self.q()["path"]); f.parent.mkdir(parents=True, exist_ok=True); f.write_bytes(self.body())
            return self.send_json({"ok": True})
        if p == "/fs/mkdir":
            Path(self.q()["path"]).mkdir(parents=True, exist_ok=True); return self.send_json({"ok": True})
        if p == "/fs/delete":
            f = Path(self.q()["path"])
            shutil.rmtree(f) if f.is_dir() else f.unlink()
            return self.send_json({"ok": True})
        if p == "/log":
            t = (DATA / "kayit.txt").read_text("utf-8", "replace") if (DATA / "kayit.txt").exists() else ""
            return self.send(t[-20000:].encode(), ct="text/plain; charset=utf-8")
        self.send_json({"error": "bilinmeyen istek"}, 404)


def udp_responder():
    while True:
        try:
            s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            s.bind(("", UDP_PORT))
            while True:
                data, addr = s.recvfrom(256)
                if data.startswith(b"SOZKLIP?"):
                    s.sendto(b"SOZKLIP!" + json.dumps({"port": PORT, "name": socket.gethostname(), "version": VERSION}).encode(), addr)
        except Exception as e:
            log("udp hata: " + str(e)); time.sleep(5)


def run_server():
    DATA.mkdir(parents=True, exist_ok=True)
    if not (DATA / "local.json").exists():
        jsave(DATA / "local.json", {"secret": secrets.token_urlsafe(24)})
    log(f"sunucu başladı {VERSION}")
    threading.Thread(target=udp_responder, daemon=True).start()
    threading.Thread(target=agent_watch, daemon=True).start()
    while True:
        srv = None
        try:
            srv = Srv(("0.0.0.0", PORT), Server)
            log("dinleniyor 0.0.0.0:%d" % PORT)
            srv.serve_forever()
        except OSError as e:
            log("port kullanımda ya da hata: " + str(e)); time.sleep(10)
        except Exception as e:
            log("sunucu hata: " + str(e)); time.sleep(5)
        finally:
            if srv:
                srv.server_close()


# ================================================================ KURULUM
TASK_XML = """<?xml version="1.0" encoding="UTF-16"?>
<Task version="1.2" xmlns="http://schemas.microsoft.com/windows/2004/02/mit/task">
 <Triggers>{trigger}</Triggers>
 <Principals><Principal id="Author">{principal}<RunLevel>HighestAvailable</RunLevel></Principal></Principals>
 <Settings>
  <MultipleInstancesPolicy>IgnoreNew</MultipleInstancesPolicy>
  <DisallowStartIfOnBatteries>false</DisallowStartIfOnBatteries><StopIfGoingOnBatteries>false</StopIfGoingOnBatteries>
  <ExecutionTimeLimit>PT0S</ExecutionTimeLimit><StartWhenAvailable>true</StartWhenAvailable>
  <RestartOnFailure><Interval>PT1M</Interval><Count>999</Count></RestartOnFailure>
 </Settings>
 <Actions Context="Author"><Exec><Command>{exe}</Command><Arguments>{args}</Arguments></Exec></Actions>
</Task>"""


def lan_ip():
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); s.connect(("10.255.255.255", 1)); ip = s.getsockname()[0]; s.close(); return ip
    except Exception:
        return "?"


def is_admin():
    try:
        return bool(ctypes.windll.shell32.IsUserAnAdmin())
    except Exception:
        return False


def install():
    if not is_admin():
        ctypes.windll.shell32.ShellExecuteW(None, "runas", str(EXE), "--install", None, 1)
        return
    DATA.mkdir(parents=True, exist_ok=True)
    target = DATA / "SozKlipSunucu.exe"
    subprocess.run(["schtasks", "/End", "/TN", "SozKlip Sunucu"], capture_output=True, creationflags=NOWIN)
    # eski kopyaları kapat ama kendini (ve onefile ana sürecini) değil
    subprocess.run(["taskkill", "/F", "/FI", "IMAGENAME eq SozKlipSunucu.exe", "/FI", f"PID ne {os.getpid()}", "/FI", f"PID ne {os.getppid()}"],
                   capture_output=True, creationflags=NOWIN)
    time.sleep(1)
    if EXE != target:
        shutil.copy2(EXE, target)
    tasks = {
        "SozKlip Sunucu": (TASK_XML.format(trigger="<BootTrigger><Enabled>true</Enabled></BootTrigger>",
                                           principal="<UserId>S-1-5-18</UserId>", exe=target, args="--server")),
        "SozKlip Masaustu": (TASK_XML.format(trigger="<LogonTrigger><Enabled>true</Enabled></LogonTrigger>",
                                             principal="<GroupId>S-1-5-32-545</GroupId>", exe=target, args="--desktop")),
    }
    for name, xml in tasks.items():
        f = DATA / (name.replace(" ", "_") + ".xml")
        f.write_text(xml, encoding="utf-16")
        for args in (["schtasks", "/Create", "/TN", name, "/XML", str(f), "/F"], ["schtasks", "/Run", "/TN", name]):
            r = subprocess.run(args, capture_output=True, creationflags=NOWIN)
            log(f"{' '.join(args[:2])} {name}: {r.returncode} {r.stdout.decode('cp857', 'replace').strip()} {r.stderr.decode('cp857', 'replace').strip()}")
    for proto in ("TCP", "UDP"):
        port = PORT if proto == "TCP" else UDP_PORT
        subprocess.run(["netsh", "advfirewall", "firewall", "delete", "rule", f"name=SozKlip {proto}"], capture_output=True, creationflags=NOWIN)
        subprocess.run(["netsh", "advfirewall", "firewall", "add", "rule", f"name=SozKlip {proto}", "dir=in", "action=allow",
                        f"protocol={proto}", f"localport={port}", "profile=any"], capture_output=True, creationflags=NOWIN)
    subprocess.run(["netsh", "advfirewall", "firewall", "delete", "rule", "name=SozKlip Program"], capture_output=True, creationflags=NOWIN)
    subprocess.run(["netsh", "advfirewall", "firewall", "add", "rule", "name=SozKlip Program", "dir=in", "action=allow",
                    f"program={target}", "profile=any"], capture_output=True, creationflags=NOWIN)
    # servis gerçekten dinliyor mu? değilse doğrudan başlat
    ok = any(up(f"http://127.0.0.1:{PORT}/hello") or time.sleep(1) for _ in range(15))
    if not ok:
        log("görev başlamadı, sunucu doğrudan başlatılıyor")
        subprocess.Popen([str(target), "--server"], creationflags=NOWIN | getattr(subprocess, "DETACHED_PROCESS", 0))
        ok = any(up(f"http://127.0.0.1:{PORT}/hello") or time.sleep(1) for _ in range(15))
    ip = lan_ip()
    log(f"kuruldu, çalışıyor={ok}, ip={ip}")
    if ok:
        msgbox(f"SözKlip Sunucu {VERSION} kuruldu ve çalışıyor.\n\nBu bilgisayarın adresi: {ip}\n"
               "Telefonda SözKlip > Bilgisayar > Bilgisayarı bul'a basın ya da bu adresi yazın.\n\n"
               f"Kayıt dosyası: {DATA / 'kayit.txt'}")
    else:
        msgbox(f"Kurulum bitti ama sunucu başlamadı.\nAyrıntılar: {DATA / 'kayit.txt'}\n"
               "Bu dosyanın içeriğini Claude'a gönderin.")


def uninstall():
    if not is_admin():
        ctypes.windll.shell32.ShellExecuteW(None, "runas", str(EXE), "--uninstall", None, 1)
        return
    for name in ("SozKlip Sunucu", "SozKlip Masaustu"):
        subprocess.run(["schtasks", "/End", "/TN", name], capture_output=True, creationflags=NOWIN)
        subprocess.run(["schtasks", "/Delete", "/TN", name, "/F"], capture_output=True, creationflags=NOWIN)
    for proto in ("TCP", "UDP"):
        subprocess.run(["netsh", "advfirewall", "firewall", "delete", "rule", f"name=SozKlip {proto}"], capture_output=True, creationflags=NOWIN)
    msgbox("SözKlip Sunucu kaldırıldı. C:\\ProgramData\\SozKlip klasörünü silebilirsiniz.")


if __name__ == "__main__":
    a = sys.argv[1:]
    if "--server" in a:
        try:
            run_server()
        except Exception:
            import traceback
            log("sunucu çöktü: " + traceback.format_exc()); raise
    elif "--desktop" in a:
        run_desktop()
    elif "--uninstall" in a:
        uninstall()
    else:
        try:
            install()
        except Exception:
            import traceback
            log("kurulum hatası: " + traceback.format_exc())
            msgbox("Kurulum hatası:\n\n" + traceback.format_exc()[-1500:])
