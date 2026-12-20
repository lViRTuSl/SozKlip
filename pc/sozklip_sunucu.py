"""SözKlip Sunucu - bilgisayarı telefondan yöneten servis (Windows).

Kurulum (bir kez, yönetici olarak):  SozKlipSunucu.exe   -> kendini kurar, Windows ile açılır.
Modlar:
  --server   : SYSTEM olarak açılışta başlar; ağ (8765/TCP, 8766/UDP), eşleştirme, komut, dosya, güç.
  --desktop  : her kullanıcı oturumunda başlar (127.0.0.1:8767); ekran görüntüsü, program açma,
               ComfyUI / LM Studio / model indirme gibi masaüstü işleri.
  --uninstall: kaldırır.
Erişim: kullanıcı kararıyla kısıtlama yok; porta gelen her isteğe cevap verir. Tüm işler kayda geçer.
"""
import ctypes, csv, io, json, os, re, secrets, shutil, socket, subprocess, sys, threading, time, urllib.parse, urllib.request, zipfile
from http.server import ThreadingHTTPServer, BaseHTTPRequestHandler
from pathlib import Path

VERSION = "0.4.7"
PORT, UDP_PORT, AGENT_PORT = 8765, 8766, 8767
COMFY, LMS = "http://127.0.0.1:8188", "http://127.0.0.1:1234"
COMFY_PORTS = (8188, 8000, 8001, 8189)  # portable: 8188, ComfyUI Desktop: 8000
UPDATE_REPOS = ("lViRTuSl/SozKlip-Sunucu", "lViRTuSl/SozKlip")  # herkese açık sürüm adresi (ilk bulunan)
DATA = Path(os.environ.get("ProgramData", "C:/ProgramData")) / "SozKlip"
EXE = Path(sys.executable if getattr(sys, "frozen", False) else __file__).resolve()
NOWIN = getattr(subprocess, "CREATE_NO_WINDOW", 0)


def own_env():
    """Kendi exe'mizi başlatırken: yeni kopya kendi geçici klasörünü açsın (PyInstaller 'temporary directory' uyarısı çıkmasın)."""
    e = {k: v for k, v in os.environ.items() if not k.startswith(("_PYI", "_MEIPASS"))}
    e["PYINSTALLER_RESET_ENVIRONMENT"] = "1"
    return e
HF = "https://huggingface.co/"
MODELS = [  # (klasör, dosya, adres, grup) - SözKlip'in kullandığı sabit liste
    ("unet", "flux1-schnell-Q4_K_S.gguf", HF + "city96/FLUX.1-schnell-gguf/resolve/main/flux1-schnell-Q4_K_S.gguf", "image"),
    ("text_encoders", "t5xxl_fp8_e4m3fn.safetensors", HF + "comfyanonymous/flux_text_encoders/resolve/main/t5xxl_fp8_e4m3fn.safetensors", "image"),
    ("text_encoders", "clip_l.safetensors", HF + "comfyanonymous/flux_text_encoders/resolve/main/clip_l.safetensors", "image"),
    ("vae", "ae.safetensors", HF + "Comfy-Org/Lumina_Image_2.0_Repackaged/resolve/main/split_files/vae/ae.safetensors", "image"),
    # zayıf ekran kartı / CPU için hafif model (ilki inemezse ikincisi)
    ("checkpoints", "DreamShaperXL_Turbo_v2_1.safetensors", HF + "Lykon/dreamshaper-xl-v2-turbo/resolve/main/DreamShaperXL_Turbo_v2_1.safetensors", "light"),
    ("checkpoints", "sd_xl_turbo_1.0_fp16.safetensors", HF + "stabilityai/sdxl-turbo/resolve/main/sd_xl_turbo_1.0_fp16.safetensors", "light"),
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
        return json.loads(Path(p).read_text("utf-8-sig"))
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


def add_err(msg):
    if msg not in dstate["errors"]:
        dstate["errors"].append(msg)
    log("uyarı: " + msg)
comfy_proc = None


def dcfg():
    return jload(Path.home() / ".sozklip.json", {})


_comfy_cache = {"t": 0, "v": None}


def find_comfy():
    if time.time() - _comfy_cache["t"] < 120:
        return _comfy_cache["v"]
    v = _find_comfy(); _comfy_cache.update(t=time.time() if v else 0, v=v)
    if v != _comfy_cache.get("logged"):
        _comfy_cache["logged"] = v; log("ComfyUI klasörü: " + str(v))
    return v


_procs = {"t": 0, "v": []}


def proc_lines():
    """Çalışan ComfyUI / LM Studio süreçlerinin komut satırları (60 sn önbellek)."""
    if time.time() - _procs["t"] > 60:
        try:
            out = subprocess.run(["powershell", "-NoProfile", "-Command",
                                  "Get-CimInstance Win32_Process | Where-Object { $_.CommandLine -match 'main.py|ComfyUI|LM Studio|lms' } | "
                                  "ForEach-Object { $_.CommandLine }"], capture_output=True, text=True, timeout=40, creationflags=NOWIN).stdout
            _procs["v"] = [x.strip() for x in out.splitlines() if x.strip()]
        except Exception:
            _procs["v"] = []
        _procs["t"] = time.time()
    return _procs["v"]


def arg_of(line, name):
    m = re.search(r"--" + name + r"[ =]+(\"([^\"]+)\"|(\S+))", line)
    return (m.group(2) or m.group(3)) if m else None


def user_dirs():
    try:
        return [u for u in Path("C:/Users").iterdir() if u.is_dir() and u.name.lower() not in ("public", "default", "default user", "all users")]
    except OSError:
        return [Path.home()]


def _probe(cur, ports, path):
    if up(cur + path):
        return cur
    for port in ports:
        u = f"http://127.0.0.1:{port}"
        if u != cur and up(u + path, 1):
            return u
    return None


def comfy_up():
    """ComfyUI'yi bilinen portlarda, bulunamazsa çalışan sürecin --port değerinde arar."""
    global COMFY
    u = _probe(COMFY, COMFY_PORTS, "/system_stats")
    if not u:
        extra = [int(x) for x in (arg_of(l, "port") for l in proc_lines() if "main.py" in l or "omfy" in l) if x and x.isdigit()]
        u = _probe(COMFY, extra, "/system_stats") if extra else None
    if u and u != COMFY:
        COMFY = u; log("ComfyUI bulundu: " + u)
    return bool(u)


def lms_ports():
    ps = [1234, 1235]
    for ud in user_dirs():
        c = jload(ud / ".lmstudio" / ".internal" / "http-server-config.json", {})
        if str(c.get("port", "")).isdigit():
            ps.insert(0, int(c["port"]))
    return ps


def lms_up():
    global LMS
    u = _probe(LMS, lms_ports(), "/v1/models")
    if u and u != LMS:
        LMS = u; log("LM Studio bulundu: " + u)
    return bool(u)


def desktop_base():
    """ComfyUI Desktop'un kurulum klasörü (models/custom_nodes burada)."""
    cands = [Path(os.environ["APPDATA"]) / "ComfyUI" / "config.json"] if os.environ.get("APPDATA") else []
    try:
        cands += list(Path("C:/Users").glob("*/AppData/Roaming/ComfyUI/config.json"))
    except OSError:
        pass
    def paths(o):  # ayar dosyasındaki tüm klasör yolları (anahtar adı değişse de)
        if isinstance(o, dict):
            for v in o.values():
                yield from paths(v)
        elif isinstance(o, list):
            for v in o:
                yield from paths(v)
        elif isinstance(o, str) and len(o) > 3 and o[1:3] in (":\\", ":/"):
            yield o
    bases = []
    for c in cands:
        cfg = jload(c, {})
        bases.append(cfg.get("basePath"))
        bases += list(paths(cfg))
    for c in cands:  # extra_models_config.yaml içindeki base_path
        y = c.with_name("extra_models_config.yaml")
        if y.exists():
            bases += re.findall(r"base_path:\s*['\"]?([^'\"\r\n]+)", y.read_text("utf-8", "replace"))
    for l in proc_lines():
        bases.append(arg_of(l, "base-directory"))
        for k in ("user-directory", "input-directory", "output-directory"):
            v = arg_of(l, k)
            if v:
                bases.append(str(Path(v).parent))
        m = re.search(r"([A-Za-z]:\\[^\"]*?)\\\.venv\\", l)
        if m:
            bases.append(m.group(1))
    bases += [str(ud / "Documents" / "ComfyUI") for ud in user_dirs()]
    bases += [str(ud / "OneDrive" / "Documents" / "ComfyUI") for ud in user_dirs()]
    for dl in "CDEFGHIJ":  # sürücü kökleri: X:\ComfyUI, X:\*\ComfyUI
        r = Path(f"{dl}:/")
        if r.exists():
            bases.append(str(r / "ComfyUI"))
            try:
                bases += [str(x) for x in r.glob("*/ComfyUI") if (x / ".venv").exists() or (x / "custom_nodes").exists()]
            except OSError:
                pass
    for b in bases:
        if b and ((Path(b.strip()) / "models").exists() or (Path(b.strip()) / "custom_nodes").exists()):
            return Path(b.strip())
    return None


def find_exe(names, globs):
    """Programı yaygın kurulum yerlerinde arar."""
    roots = [Path(os.environ[k]) for k in ("LOCALAPPDATA", "ProgramFiles", "ProgramFiles(x86)") if os.environ.get(k)]
    roots += [ud / "AppData" / "Local" for ud in user_dirs()]
    for r in roots:
        for n in names:
            if (r / n).exists():
                return r / n
        for g in globs:
            try:
                for p in r.glob(g):
                    return p
            except OSError:
                pass
    return None


_dexe = {}


def desktop_exe():
    p = find_exe(["Programs/@comfyorgcomfyui-electron/ComfyUI.exe", "Programs/ComfyUI/ComfyUI.exe", "ComfyUI/ComfyUI.exe"],
                 ["Programs/*omfy*/ComfyUI.exe", "Programs/*omfy*/*/ComfyUI.exe"])
    if p:
        return p
    if "v" not in _dexe:  # kayıt defteri (Program Ekle/Kaldır) ve Başlat menüsü kısayolları
        ps = r"""
$r = @()
foreach ($k in 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall\*','HKLM:\Software\Microsoft\Windows\CurrentVersion\Uninstall\*','HKLM:\Software\WOW6432Node\Microsoft\Windows\CurrentVersion\Uninstall\*') {
  Get-ItemProperty $k -ErrorAction SilentlyContinue | Where-Object { $_.DisplayName -like '*ComfyUI*' } | ForEach-Object { $r += $_.DisplayIcon; $r += $_.InstallLocation }
}
$sh = New-Object -ComObject WScript.Shell
foreach ($d in "$env:APPDATA\Microsoft\Windows\Start Menu","$env:ProgramData\Microsoft\Windows\Start Menu","$env:USERPROFILE\Desktop","$env:PUBLIC\Desktop") {
  Get-ChildItem $d -Recurse -Filter '*ComfyUI*.lnk' -ErrorAction SilentlyContinue | ForEach-Object { $r += $sh.CreateShortcut($_.FullName).TargetPath }
}
$r | Where-Object { $_ } | ForEach-Object { $_ }
"""
        found = None
        try:
            out = subprocess.run(["powershell", "-NoProfile", "-Command", ps], capture_output=True, text=True, timeout=40, creationflags=NOWIN).stdout
            for line in out.splitlines():
                c = Path(line.strip().strip('"').split(",")[0])
                c = c / "ComfyUI.exe" if c.suffix.lower() != ".exe" else c
                if c.exists() and "uninstall" not in c.name.lower():
                    found = c; break
        except Exception as e:
            log("ComfyUI kısayol araması: " + str(e))
        _dexe["v"] = found
        log(f"ComfyUI Desktop programı: {found}")
    return _dexe["v"]


def lms_app():
    return find_exe(["Programs/LM Studio/LM Studio.exe", "Programs/lm-studio/LM Studio.exe", "LM Studio/LM Studio.exe"], ["Programs/*M*Studio*/LM Studio.exe"])


def comfy_base_live():
    """Çalışan ComfyUI'ye kendi model klasörünü sorar (Desktop/portable fark etmez)."""
    if not comfy_up():
        return None
    try:
        fp = http_json(COMFY + "/internal/folder_paths", timeout=10)
        for key in ("checkpoints", "vae", "unet", "diffusion_models", "text_encoders", "loras"):
            for d in (fp.get(key) or [[]])[0]:
                m = Path(d).parent
                if m.name.lower() == "models" and m.exists():
                    return m.parent
    except Exception as e:
        log("folder_paths okunamadı: " + str(e))
    try:
        argv = http_json(COMFY + "/system_stats", timeout=10).get("system", {}).get("argv", [])
        for k in ("--base-directory", "--user-directory", "--input-directory", "--output-directory"):
            if k in argv and argv.index(k) + 1 < len(argv):
                b = Path(argv[argv.index(k) + 1])
                b = b if k == "--base-directory" else b.parent
                if (b / "models").exists():
                    return b
    except Exception:
        pass
    return None


def _find_comfy():
    live = comfy_base_live()
    if live:
        return live
    p = dcfg().get("comfy_dir")
    if p and ((Path(p) / "main.py").exists() or (Path(p) / "models").exists()):
        return Path(p)
    b = desktop_base()
    if b:
        log("ComfyUI Desktop klasörü: " + str(b))
        return b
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
    if comfy_up():
        return True
    cdir = find_comfy()
    if not (cdir and (cdir / "main.py").exists()):
        exe = desktop_exe()
        if not exe:
            add_err("ComfyUI bulunamadı (ComfyUI Desktop ya da portable kurun).")
            return False
        log("ComfyUI Desktop başlatılıyor " + str(exe))
        subprocess.Popen([str(exe)])
        for _ in range(150):
            if comfy_up():
                return True
            time.sleep(2)
        return False
    args = [emb_python(cdir), "-s", str(cdir / "main.py"), "--port", "8188", "--disable-auto-launch", "--preview-method", "none"]
    if (cdir.parent / "python_embeded").exists():
        args.append("--windows-standalone-build")
    log("ComfyUI başlatılıyor " + str(cdir))
    comfy_proc = subprocess.Popen(args, cwd=str(cdir.parent), creationflags=getattr(subprocess, "CREATE_NEW_CONSOLE", 0))
    for _ in range(120):
        if comfy_up():
            return True
        time.sleep(2)
    return False


def lms_exe():
    w = shutil.which("lms")
    if w:
        return w
    for h in [Path.home()] + user_dirs():
        for p in (h / ".lmstudio" / "bin" / "lms.exe", h / ".cache" / "lm-studio" / "bin" / "lms.exe"):
            if p.exists():
                return str(p)
    return None


def start_lms():
    if lms_up():
        return True
    exe, app = lms_exe(), lms_app()
    log(f"LM Studio başlatılıyor: lms={exe} uygulama={app}")
    if exe:
        subprocess.run([exe, "server", "start"], capture_output=True, timeout=90, creationflags=NOWIN)
        if lms_up():
            return True
    if app:
        subprocess.Popen([str(app)])
        for _ in range(45):
            time.sleep(2)
            if exe and _ % 5 == 4:
                subprocess.run([exe, "server", "start"], capture_output=True, timeout=90, creationflags=NOWIN)
            if lms_up():
                return True
    add_err("LM Studio sunucusu açılamadı: LM Studio'da Developer > Start Server'a basın." if app or exe
                            else "LM Studio bulunamadı (lmstudio.ai'den kurun).")
    return False


def hf_sha(url):
    """resolve adresinden HF API ile dosyanın gerçek SHA-256 değeri (yoksa None)."""
    try:
        rest = url.split("huggingface.co/", 1)[1]
        repo, path = rest.split("/resolve/main/", 1)
        folder = path.rsplit("/", 1)[0] if "/" in path else ""
        for o in http_json(f"https://huggingface.co/api/models/{repo}/tree/main/{folder}", timeout=20):
            if o.get("path") == path:
                return (o.get("lfs") or {}).get("oid"), (o.get("lfs") or {}).get("size") or o.get("size")
    except Exception:
        pass
    return None, None


def sha256_file(f):
    import hashlib
    h = hashlib.sha256()
    with open(f, "rb") as fp:
        for b in iter(lambda: fp.read(1 << 20), b""):
            h.update(b)
    return h.hexdigest()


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
            if "huggingface.co" in url:
                d["status"] = "doğrulanıyor"
                sha, size = hf_sha(url)
                if size and part.stat().st_size != size:
                    part.unlink(); raise IOError("boyut tutmuyor")
                if sha and sha256_file(part) != sha:
                    part.unlink(); raise IOError("dosya bozuk (SHA-256)")
            part.replace(dest); d["status"] = "tamam"; log("indirildi " + dest.name)
            return True
        except urllib.error.HTTPError as e:
            d["status"] = f"HTTP {e.code}"
            if e.code in (401, 403, 404):
                break  # erişim yok: tekrar denemek boşuna
            time.sleep(min(60, 5 * (attempt + 1)))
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
    py = emb_python(cdir)
    req = node / "requirements.txt"
    pip = [py, "-s", "-m", "pip", "install"] + (["-r", str(req)] if req.exists() else ["gguf"])
    log(f"ComfyUI-GGUF kuruldu: {node} (python: {py})")
    if subprocess.run(pip, capture_output=True, timeout=900, creationflags=NOWIN).returncode:
        subprocess.run([py, "-m", "ensurepip", "--upgrade"], capture_output=True, timeout=600, creationflags=NOWIN)
        subprocess.run(pip, capture_output=True, timeout=900, creationflags=NOWIN)
    return True


_gpu = {}


def gpu_names():
    if "v" not in _gpu:
        try:
            out = subprocess.run(["powershell", "-NoProfile", "-Command", "(Get-CimInstance Win32_VideoController).Name"],
                                 capture_output=True, text=True, timeout=30, creationflags=NOWIN).stdout
            _gpu["v"] = [x.strip() for x in out.splitlines() if x.strip() and "basic" not in x.lower() and "virtual" not in x.lower()]
        except Exception:
            _gpu["v"] = []
    return _gpu["v"]


def comfy_device():
    """ComfyUI'nin kullandığı cihaz ve gerçek motor. PyTorch, AMD ROCm (HIP) derlemelerinde de cihazı "cuda" diye adlandırır;
    motoru pytorch_version (+rocm / +cu) ve kart adından çıkarıyoruz."""
    try:
        st = http_json(COMFY + "/system_stats", timeout=5)
        dv = (st.get("devices") or [{}])[0]
        tv = str(st.get("system", {}).get("pytorch_version", "")).lower()
        typ, raw = dv.get("type", ""), dv.get("name", "")
        name = re.sub(r"^(cuda|xpu|privateuseone|hip):\d+\s*", "", raw).split(" : ")[0].strip() or raw
        low = raw.lower()
        if typ == "cpu":
            eng = "CPU"
        elif "rocm" in tv or "hip" in tv or (typ == "cuda" and ("amd" in low or "radeon" in low)):
            eng = "ROCm"
        elif typ == "cuda":
            eng = "CUDA"
        elif typ == "privateuseone" or "directml" in low:
            eng = "DirectML"
        elif typ == "xpu":
            eng = "Intel XPU"
        else:
            eng = typ or "?"
        return {"type": typ, "name": name, "engine": eng, "torch": tv, "vram": int(dv.get("vram_total", 0) or 0)}
    except Exception:
        return None


def profile():
    """flux: NVIDIA CUDA >=5.5 GB ya da ROCm/XPU >=12 GB; light (SDXL Turbo): diğerleri.
    Gerekçe: RX 6600 (gfx1032) ROCm'de ComfyUI bf16 seçiyor ve fp16'ya göre ~3.6 kat yavaş (ComfyUI #16535);
    12B'lik FLUX bu kartta görsel başına dakikalar sürer, 2.6B'lik SDXL Turbo çok daha hızlıdır."""
    dev = comfy_device() if comfy_up() else None
    if dev:
        e, v = dev.get("engine"), dev["vram"]
        p = "flux" if (e == "CUDA" and v >= 5.5e9) or (e in ("ROCm", "Intel XPU") and v >= 12e9) else "light"
        dev["video"] = p == "flux" and (e == "CUDA" or v >= 16e9)
        try:
            jsave(DATA / "profile.json", {"p": p, "dev": dev})
        except Exception:
            pass
        return p, dev
    c = jload(DATA / "profile.json", {})
    if c.get("p"):
        return c["p"], c.get("dev")
    return ("flux" if any("nvidia" in g.lower() for g in gpu_names()) else "light"), None


def need_models(cdir, video, prof):
    """Eksik modeller; her öğe birbirinin yerine geçebilen seçenekler listesi."""
    has = (lambda m: (cdir / "models" / m[0] / m[1]).exists()) if cdir else (lambda m: False)
    out = []
    for g in (["image"] + (["video"] if video else [])) if prof == "flux" else ["light"]:
        ms = [m for m in MODELS if m[3] == g]
        if g == "light":
            if not any(has(m) for m in ms):
                out.append(ms)
        else:
            out += [[m] for m in ms if not has(m)]
    return out


def missing(cdir, video, prof=None):
    return [a[0] for a in need_models(cdir, video, prof or profile()[0])]


def setup(video):
    global comfy_proc
    if dstate["busy"]:
        return
    dstate.update(busy=True, errors=[])
    try:
        if not comfy_up():
            dstate["step"] = "ComfyUI başlatılıyor"
            start_comfy(); _comfy_cache["t"] = 0
        cdir = find_comfy()
        if not cdir:
            add_err("ComfyUI klasörü bulunamadı. ComfyUI'yi (Desktop ya da portable) açıp tekrar deneyin; ayrıntı kayit.txt'de.")
            return
        if not comfy_up():
            dstate["step"] = "ComfyUI başlatılıyor (ekran kartı tespiti)"
            start_comfy()
        prof, dev = profile()
        video = video and (dev or {}).get("video", True)
        log(f"kurulum: klasör={cdir} mod={prof} video={video}")
        new_node = ensure_gguf(cdir) if prof == "flux" else False
        for alts in need_models(cdir, video, prof):
            for sub, name, url, _ in alts:
                dstate["step"] = "İndiriliyor: " + name
                if download(url, cdir / "models" / sub / name):
                    break
            else:
                add_err("İndirilemedi: " + alts[0][1])
        if new_node and comfy_up():
            dstate["step"] = "ComfyUI yeniden başlatılıyor (yeni düğüm)"
            log("ComfyUI yeniden başlatılıyor")
            if comfy_proc:
                comfy_proc.terminate(); comfy_proc = None
            elif not (cdir / "main.py").exists():  # ComfyUI Desktop: uygulamayı kapatıp yeniden aç
                subprocess.run(["taskkill", "/F", "/T", "/IM", "ComfyUI.exe"], capture_output=True, creationflags=NOWIN)
            else:
                for rp in ("/api/manager/reboot", "/manager/reboot", "/v2/manager/reboot"):
                    try:
                        urllib.request.urlopen(COMFY + rp, timeout=10); break
                    except Exception:
                        pass
            for _ in range(30):  # kapanmasını bekle
                if not comfy_up():
                    break
                time.sleep(2)
            time.sleep(3)
            if not start_comfy():
                add_err("Yeni düğüm kuruldu ama ComfyUI yeniden açılamadı: ComfyUI'yi kapatıp açın.")
        dstate["step"] = "Servisler başlatılıyor"
        start_comfy(); start_lms()
        dstate["step"] = "Hazır"
    except Exception as e:
        add_err(str(e))
    finally:
        dstate["busy"] = False


def sozklip_status():
    cdir = find_comfy()
    prof, dev = profile()
    return {"comfy": {"dir": str(cdir) if cdir else None, "running": comfy_up(), "url": COMFY,
                      "kind": "portable" if cdir and (cdir / "main.py").exists() else "desktop" if cdir else None,
                      "gguf_node": bool(cdir and (cdir / "custom_nodes" / "ComfyUI-GGUF").exists())},
            "gpu": gpu_names(), "device": dev, "profile": prof,
            "tip": ("Hız için: ComfyUI Desktop > Startup arguments > Raw arguments alanına --force-fp16 ekleyip yeniden başlatın "
                    "(RX 6000 serisinde ComfyUI aksi halde ~3.5 kat yavaş bf16 kullanabiliyor)."
                    if dev and dev.get("engine") == "ROCm" and re.search(r"RX\s*6\d{3}", dev.get("name", "")) else ""),
            "lmstudio": {"running": lms_up(), "cli": bool(lms_exe()), "app": str(lms_app() or ""), "url": LMS},
            "missing_image": [m[1] for m in missing(cdir, False, prof)],
            "missing_video": [m[1] for m in missing(cdir, True, prof) if m[3] == "video"],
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
        if p == "/lms_load":
            return self.send_json(lms_load(self.jbody().get("model", "")))
        if p == "/setup":
            threading.Thread(target=setup, args=(self.q().get("video") == "1",), daemon=True).start()
            return self.send_json({"ok": True})
        if p == "/start":
            dstate["errors"] = []
            threading.Thread(target=lambda: (start_comfy(), start_lms()), daemon=True).start()
            return self.send_json({"ok": True})
        if p == "/restart":  # güncellemeden sonra yeni exe ile yeniden aç
            subprocess.Popen([str(DATA / "SozKlipSunucu.exe"), "--desktop"], creationflags=getattr(subprocess, "DETACHED_PROCESS", 0), env=own_env())
            threading.Timer(1, quit_desktop).start()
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


_tray = {"icon": None}


def quit_desktop():
    try:
        if _tray["icon"]:
            _tray["icon"].stop()
    except Exception:
        pass
    os._exit(0)


def tray():
    """Saatin yanında SözKlip simgesi (menüden durum, başlatma, güncelleme)."""
    try:
        import pystray
        from PIL import Image, ImageDraw
    except Exception as e:
        log("tepsi simgesi yok: " + str(e)); return
    img = Image.new("RGBA", (64, 64), (0, 0, 0, 0))
    dr = ImageDraw.Draw(img)
    dr.ellipse((2, 2, 62, 62), fill=(124, 77, 255)); dr.polygon([(25, 17), (25, 47), (49, 32)], fill=(255, 255, 255))

    def bg(f):
        return lambda *_: threading.Thread(target=f, daemon=True).start()

    def update():
        try:
            r = http_json(f"http://127.0.0.1:{PORT}/update", {}, timeout=300)
            msgbox(r.get("msg", "?"))
        except Exception as e:
            msgbox("Güncelleme denetlenemedi: " + str(e))

    def info():
        st = sozklip_status()
        c, l = st["comfy"], st["lmstudio"]
        msgbox(f"SözKlip Sunucu {VERSION}\nAdres: {lan_ip()}\n\n"
               f"ComfyUI: {'çalışıyor ' + str(c.get('url')) if c['running'] else 'kapalı'}\nKlasör: {c.get('dir') or 'bulunamadı'}\n"
               f"LM Studio: {'çalışıyor ' + str(l.get('url')) if l['running'] else 'kapalı'} (lms: {'var' if l['cli'] else 'yok'})\n"
               f"Ekran kartı: {', '.join(st['gpu']) or '?'}\nMod: {'FLUX' if st['profile'] == 'flux' else 'SDXL Turbo'}")

    menu = pystray.Menu(
        pystray.MenuItem(f"SözKlip Sunucu {VERSION} · {lan_ip()}", None, enabled=False),
        pystray.MenuItem("Durum", bg(info), default=True),
        pystray.MenuItem("ComfyUI ve LM Studio'yu başlat", bg(lambda: (start_comfy(), start_lms()))),
        pystray.MenuItem("Güncelleştirmeleri denetle", bg(update)),
        pystray.MenuItem("Kayıt dosyasını aç", lambda *_: os.startfile(str(DATA / "kayit.txt"))),
        pystray.MenuItem("Simgeyi gizle", lambda icon, _: icon.stop()),
    )
    _tray["icon"] = pystray.Icon("SozKlip", img, f"SözKlip Sunucu {VERSION}", menu)
    _tray["icon"].run()


def run_desktop():
    log("masaüstü yardımcısı başladı: " + os.environ.get("USERNAME", ""))

    def found():  # bulunan programları kayda yaz
        log(f"bulunanlar: ComfyUI klasörü={find_comfy()} çalışıyor={comfy_up()} ({COMFY}) Desktop exe={desktop_exe()} | "
            f"LM Studio lms={lms_exe()} uygulama={lms_app()} çalışıyor={lms_up()} ({LMS}) | ekran kartı={gpu_names()}")
        time.sleep(15)
        if dcfg().get("autostart", True) and missing(find_comfy(), False) == []:
            start_comfy()
        start_lms()

    threading.Thread(target=found, daemon=True).start()

    def watchdog():  # sunucu kapalı kalırsa görevini yeniden başlat
        down = 0
        while True:
            time.sleep(60)
            down = 0 if up(f"http://127.0.0.1:{PORT}/hello", 5) else down + 1
            if down >= 2:
                r = subprocess.run(["schtasks", "/Run", "/TN", "SozKlip Sunucu"], capture_output=True, creationflags=NOWIN)
                log(f"sunucu yanıt vermiyor, görev yeniden başlatıldı: {r.returncode}")
                down = 0

    threading.Thread(target=watchdog, daemon=True).start()

    def serve():
        while True:
            try:
                Srv(("127.0.0.1", AGENT_PORT), Agent).serve_forever()
            except Exception as e:
                log("yardımcı hata: " + str(e)); time.sleep(5)

    threading.Thread(target=serve, daemon=True).start()
    tray()
    while True:  # simge gizlense de yardımcı çalışmaya devam eder
        time.sleep(3600)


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

        if p == "/jobs" and self.command == "POST":
            j = self.jbody(); import base64
            mp3 = base64.b64decode(j.pop("mp3_b64"))
            return self.send_json({"id": new_job(j, mp3)})
        if p == "/jobs":
            return self.send_json(jobs_list())
        if p.startswith("/jobs/"):
            parts = p.split("/")  # /jobs/<id>[/file|/cancel|/delete]
            jid = parts[2]; j = jread(jid)
            if not j:
                return self.send_json({"error": "iş yok"}, 404)
            act = parts[3] if len(parts) > 3 else ""
            if act == "file":
                f = jpath(jid) / Path(self.q().get("name", "final.mp4")).name
                if self.q().get("thumb") and f.suffix == ".png":
                    from PIL import Image
                    im = Image.open(f).convert("RGB"); im.thumbnail((480, 480)); b = io.BytesIO(); im.save(b, "JPEG", quality=80)
                    return self.send(b.getvalue(), ct="image/jpeg")
                return self.send(f.read_bytes(), ct="video/mp4" if f.suffix == ".mp4" else "image/png")
            if act == "cancel":
                jupdate(j, cancel=True, status="cancelled" if j["status"] == "queued" else j["status"]); return self.send_json({"ok": True})
            if act == "retry":
                jupdate(j, cancel=False, status="queued", error=None); _job_event.set(); return self.send_json({"ok": True})
            if act == "delete":
                shutil.rmtree(jpath(jid), ignore_errors=True); return self.send_json({"ok": True})
            j.pop("plan_prompt", None)
            return self.send_json(j)
        if p.startswith("/comfy/"):
            comfy_up()
            return self.proxy(COMFY, self.path[6:])
        if p.startswith("/llm/"):
            lms_up()
            return self.proxy(LMS, self.path[4:])
        if p == "/update":
            if self.command == "POST":
                try:
                    tag = upd["latest"] = latest_release()[0]
                except Exception as e:
                    return self.send_json({"msg": f"Güncelleme adresine ulaşılamadı: {e}"[:250]})
                if vtuple(tag) <= vtuple(VERSION) and self.q().get("force") != "1":
                    return self.send_json({"msg": f"Güncel ({VERSION})."})
                threading.Thread(target=do_update, kwargs={"force": True}, daemon=True).start()
                return self.send_json({"msg": f"{tag} indiriliyor; sunucu bitince kendini yeniden başlatır (1-2 dakika)."})
            try:
                upd["latest"] = latest_release()[0]
            except Exception as e:
                upd["error"] = str(e)[:200]
            return self.send_json({"current": VERSION, **upd})
        if p == "/llm_models":
            try:
                ms = llm_models()
                return self.send_json({"models": ms, "auto": pick_llm()})
            except Exception as e:
                return self.send_json({"models": [], "auto": None, "error": str(e)})
        if p == "/sozklip/status":
            if agent_up():
                st = agent("/status"); st["desktop"] = True
            else:
                prof, dev = profile()
                st = {"desktop": False, "comfy": {"running": comfy_up(), "url": COMFY}, "lmstudio": {"running": lms_up(), "url": LMS},
                      "gpu": gpu_names(), "device": dev, "profile": prof,
                      "errors": ["Masaüstü yardımcısı kapalı: bilgisayarda oturum açın ya da SozKlipSunucu.exe'yi bir kez çalıştırın."]}
            st["version"] = VERSION; st["update"] = upd
            st["encoder"] = _enc_cache.get("name") or "deneniyor"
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


upd = {"latest": None, "state": ""}


def vtuple(v):
    return tuple(int(x) for x in re.findall(r"\d+", v or "0")[:3])


def latest_release():
    err = None
    for repo in UPDATE_REPOS:
        try:
            r = http_json(f"https://api.github.com/repos/{repo}/releases/latest", timeout=20,
                          headers={"Accept": "application/vnd.github+json", "User-Agent": "SozKlip"})
            url = next(a["browser_download_url"] for a in r.get("assets", []) if a["name"] == "SozKlipSunucu.exe")
            return r["tag_name"].lstrip("v"), url
        except Exception as e:
            err = e
    raise RuntimeError(f"güncelleme adresine ulaşılamadı ({err})")


def do_update(force=False):
    try:
        if upd["state"] == "iniyor":
            return "Zaten güncelleniyor."
        tag, url = latest_release(); upd["latest"] = tag
        if vtuple(tag) <= vtuple(VERSION) and not force:
            return f"Güncel ({VERSION})."
        target = DATA / "SozKlipSunucu.exe"
        if not getattr(sys, "frozen", False) or not target.exists():
            return "Güncelleme yalnız kurulu exe'de çalışır."
        upd["state"] = "iniyor"
        new = DATA / "SozKlipSunucu.new.exe"
        new.unlink(missing_ok=True)
        if not download(url, new) or new.stat().st_size < 5_000_000 or new.read_bytes()[:2] != b"MZ":
            upd["state"] = "hata"; return "İndirme başarısız."
        old = DATA / "SozKlipSunucu.old.exe"
        try:
            old.unlink(missing_ok=True)
        except OSError:
            pass
        target.replace(old)  # çalışan exe'nin adı değiştirilebilir
        new.replace(target)
        log(f"güncellendi {VERSION} -> {tag}, yeniden başlıyor")
        upd["state"] = "yeniden başlıyor"
        try:
            agent("/restart", {}, timeout=5)
        except Exception:
            pass
        restart_server(target)
        return f"{tag} indirildi, sunucu yeniden başlıyor (yarım dakika içinde)."
    except Exception as e:
        upd["state"] = "hata"; return "Güncelleme hatası: " + str(e)[:200]


def restart_server(exe):
    """Yeni kopyayı doğrudan başlatır, sonra bu kopya kapanır (yeni kopya kilit boşalınca devralır)."""
    fl = NOWIN | getattr(subprocess, "DETACHED_PROCESS", 0) | getattr(subprocess, "CREATE_NEW_PROCESS_GROUP", 0)
    for extra in (0x01000000, 0):  # önce görev zamanlayıcı işinden kopararak dene
        try:
            subprocess.Popen([str(exe), "--server"], creationflags=fl | extra, close_fds=True, env=own_env())
            log("yeni sunucu kopyası başlatıldı")
            break
        except Exception as e:
            log("yeni kopya başlatılamadı: " + str(e))
    threading.Timer(2, lambda: os._exit(0)).start()


_mutex = {}


def single_instance():
    """Aynı anda tek sunucu (iki iş kuyruğu çalışmasın); önceki kapanana kadar bekler."""
    try:
        k = ctypes.WinDLL("kernel32", use_last_error=True)
        k.CreateMutexW.restype = ctypes.c_void_p
        k.CreateMutexW.argtypes = (ctypes.c_void_p, ctypes.c_int, ctypes.c_wchar_p)
        k.CloseHandle.argtypes = (ctypes.c_void_p,)
    except Exception:
        return
    waited = False
    while True:
        h = k.CreateMutexW(None, 0, "Global\\SozKlipSunucu")
        if h and ctypes.get_last_error() != 183:
            _mutex["h"] = h  # süreç bitene kadar açık kalır
            return
        if h:
            k.CloseHandle(h)
        if not waited:
            log("başka sunucu kopyası çalışıyor, kapanması bekleniyor"); waited = True
        time.sleep(3)


def ensure_firewall():
    """8765/TCP ve 8766/UDP kuralları yoksa ekler (port bazlı, exe değişse de geçerli)."""
    for proto, port in (("TCP", PORT), ("UDP", UDP_PORT)):
        name = f"name=SozKlip {proto}"
        if subprocess.run(["netsh", "advfirewall", "firewall", "show", "rule", name], capture_output=True, creationflags=NOWIN).returncode:
            r = subprocess.run(["netsh", "advfirewall", "firewall", "add", "rule", name, "dir=in", "action=allow",
                                f"protocol={proto}", f"localport={port}", "profile=any"], capture_output=True, creationflags=NOWIN)
            log(f"güvenlik duvarı kuralı eklendi {proto} {port}: {r.returncode}")


def auto_update():
    time.sleep(120)
    while True:
        try:
            if jload(DATA / "config.json", {}).get("auto_update", True) and \
                    not any(j.get("status") in ("running", "queued") for j in jobs_list()):
                tag, _ = latest_release(); upd["latest"] = tag
                if vtuple(tag) > vtuple(VERSION):
                    log("otomatik güncelleme: " + do_update())
        except Exception as e:
            upd["error"] = str(e)[:200]
        time.sleep(6 * 3600)


def run_server():
    DATA.mkdir(parents=True, exist_ok=True)
    if not (DATA / "local.json").exists():
        jsave(DATA / "local.json", {"secret": secrets.token_urlsafe(24)})
    single_instance()
    log(f"sunucu başladı {VERSION} (pid {os.getpid()})")
    jsave(DATA / "version.json", {"v": VERSION})
    try:
        ensure_firewall()
    except Exception as e:
        log("güvenlik duvarı denetlenemedi: " + str(e))
    threading.Thread(target=udp_responder, daemon=True).start()
    threading.Thread(target=agent_watch, daemon=True).start()
    threading.Thread(target=job_worker, daemon=True).start()
    threading.Thread(target=lambda: (time.sleep(30), ensure_ffmpeg(), venc()), daemon=True).start()
    threading.Thread(target=auto_update, daemon=True).start()
    try:
        (DATA / "SozKlipSunucu.old.exe").unlink(missing_ok=True)
    except OSError:
        pass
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


# ================================================================ İŞ KUYRUĞU (bilgisayarda klip üretimi)
JOBS = DATA / "jobs"
FFMPEG_ZIP = "https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/ffmpeg-master-latest-win64-gpl.zip"
_jobs_lock = threading.Lock()
_job_event = threading.Event()


def ffmpeg_path():
    f = DATA / "ffmpeg" / "ffmpeg.exe"
    if f.exists():
        return str(f)
    return shutil.which("ffmpeg")


def ensure_ffmpeg():
    if ffmpeg_path():
        return ffmpeg_path()
    log("ffmpeg indiriliyor")
    z = DATA / "ffmpeg.zip"
    req = urllib.request.Request(FFMPEG_ZIP, headers={"User-Agent": "SozKlip"})
    with urllib.request.urlopen(req, timeout=120) as r, open(z, "wb") as f:
        shutil.copyfileobj(r, f, 1 << 20)
    (DATA / "ffmpeg").mkdir(exist_ok=True)
    with zipfile.ZipFile(z) as zf:
        for n in zf.namelist():
            if n.endswith("/bin/ffmpeg.exe") or n.endswith("/bin/ffprobe.exe"):
                (DATA / "ffmpeg" / Path(n).name).write_bytes(zf.read(n))
    z.unlink(missing_ok=True)
    return ffmpeg_path()


def jpath(jid):
    return JOBS / jid


def jread(jid):
    return jload(jpath(jid) / "job.json", None)


def jwrite(job):
    with _jobs_lock:
        jsave(jpath(job["id"]) / "job.json", job)


def jupdate(job, **kw):
    job.update(kw); job["updated"] = time.time(); jwrite(job)


def llm_models():
    """LM Studio'daki sohbet modelleri; yüklü olanlar işaretli."""
    try:
        d = http_json(LMS + "/api/v0/models", timeout=10).get("data", [])
        out = [{"id": m["id"], "loaded": m.get("state") == "loaded"} for m in d if m.get("type") in ("llm", "vlm")]
        if out:
            return out
    except Exception:
        pass
    d = http_json(LMS + "/v1/models", timeout=10).get("data", [])
    return [{"id": m["id"], "loaded": False} for m in d if "embed" not in m["id"].lower()]


def pick_llm(want=""):
    ms = llm_models()
    ids = [m["id"] for m in ms]
    if want and want in ids:
        return want
    return next((m["id"] for m in ms if m["loaded"]), ids[0] if ids else None)


def llm_loaded():
    try:
        return [m["id"] for m in http_json(LMS + "/api/v0/models", timeout=10).get("data", []) if m.get("state") == "loaded"]
    except Exception:
        return None  # eski LM Studio: bilinmiyor


def lms_load(model):
    """Masaüstü yardımcısında: modeli ekran kartına, geniş bağlamla yükler."""
    exe = lms_exe()
    if not exe:
        return {"ok": False, "out": "lms bulunamadı"}
    r = subprocess.run([exe, "load", model, "--gpu", "max", "--context-length", "16384", "-y"],
                       capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=900, creationflags=NOWIN)
    out = (r.stdout + r.stderr).strip()[-400:]
    log(f"lms load {model}: {r.returncode} {out}")
    return {"ok": r.returncode == 0, "out": out}


def llm_chat(prompt, want="", timeout=600, on_step=None):
    mid = pick_llm(want)
    if not mid:
        raise RuntimeError("LM Studio'da model yok")
    loaded = llm_loaded()
    if loaded is not None and mid not in loaded:
        if on_step:
            on_step(f"Model yükleniyor: {mid}")
        r = None
        if agent_up():
            try:
                r = agent("/lms_load", {"model": mid}, timeout=930)
            except Exception as e:
                r = {"ok": False, "out": str(e)}
        if not (llm_loaded() or []) and loaded == []:
            log(f"model yüklenemedi ({r}); LM Studio'nun kendisi yüklemeyi deneyecek")
    if on_step:
        on_step(f"Sahne istemleri yazılıyor ({mid})")
    r = http_json(LMS + "/v1/chat/completions", {"model": mid, "temperature": 0.8,
                                                  "messages": [{"role": "user", "content": prompt}]}, timeout=timeout)
    return mid, r["choices"][0]["message"]["content"]


def clean_json(s):
    s = s.strip()
    for p in ("```json", "```"):
        if s.startswith(p):
            s = s[len(p):]
    s = s.rstrip("`").strip()
    i = min([k for k in (s.find("{"), s.find("[")) if k >= 0] or [0])
    return json.loads(s[i:])


def comfy_errors(body):
    try:
        j = json.loads(body)
        msgs = []
        for nid, ne in (j.get("node_errors") or {}).items():
            for e in ne.get("errors", []):
                msgs.append(f"{ne.get('class_type', nid)}: {e.get('details') or e.get('message')}")
        return "; ".join(msgs) or (j.get("error") or {}).get("message") or body[:300]
    except Exception:
        return body[:300]


def comfy_run(wf, save_node, timeout=1800):
    try:
        pid = http_json(COMFY + "/prompt", {"prompt": wf, "client_id": "sozklip-pc"})["prompt_id"]
    except urllib.error.HTTPError as e:
        raise RuntimeError("ComfyUI isteği reddetti: " + comfy_errors(e.read().decode("utf-8", "replace")))
    t0 = time.time()
    while time.time() - t0 < timeout:
        time.sleep(1.5)
        h = http_json(COMFY + f"/history/{pid}").get(pid)
        if not h:
            continue
        st = h.get("status", {})
        if st.get("status_str") == "error":
            raise RuntimeError("ComfyUI hata: " + json.dumps(st.get("messages"))[:300])
        imgs = h.get("outputs", {}).get(save_node, {}).get("images")
        if imgs:
            out = []
            for im in imgs:
                q = urllib.parse.urlencode({"filename": im["filename"], "subfolder": im.get("subfolder", ""), "type": im.get("type", "output")})
                with urllib.request.urlopen(COMFY + "/view?" + q, timeout=120) as r:
                    out.append(r.read())
            return out
    raise RuntimeError("ComfyUI zaman aşımı")


def comfy_choices(node, field):
    try:
        info = http_json(COMFY + f"/object_info/{node}", timeout=20).get(node)
    except Exception:
        return None  # düğüm yok
    if not info:
        return None
    inp = info.get("input", {})
    spec = inp.get("required", {}).get(field) or inp.get("optional", {}).get(field)
    if not spec:
        return []
    opts = spec[0] if isinstance(spec[0], list) else spec[1].get("options", []) if len(spec) > 1 and isinstance(spec[1], dict) else []
    return [str(x) for x in opts]


def pick(opts, *keys):
    for k in keys:
        for o in opts or []:
            if all(p in o.lower() for p in k.split("+")):
                return o
    return None


NAMES = {}


def preflight(video, prof="flux"):
    """Gereken her şey hazır mı? Eksikler için açık Türkçe liste döner, yoksa []."""
    miss = []
    if prof == "light":
        ck = comfy_choices("CheckpointLoaderSimple", "ckpt_name") or []
        NAMES["ckpt"] = pick(ck, "dreamshaperxl+turbo", "dreamshaper+turbo", "sd_xl_turbo", "sdxl+turbo", "xl+turbo") \
            or miss.append("Hafif görsel modeli (models/checkpoints/DreamShaperXL_Turbo_v2_1.safetensors)")
        return miss
    g = comfy_choices("UnetLoaderGGUF", "unet_name")
    if g is None:
        miss.append("ComfyUI-GGUF düğümü (ComfyUI/custom_nodes/ComfyUI-GGUF) yüklü değil ya da ComfyUI yeniden başlatılmadı")
    else:
        NAMES["unet"] = pick(g, "flux+schnell+.gguf", "flux+.gguf") or miss.append("FLUX GGUF modeli (models/unet/flux1-schnell-Q4_K_S.gguf)")
    clips = comfy_choices("DualCLIPLoader", "clip_name1") or []
    NAMES["t5"] = pick(clips, "t5xxl") or miss.append("T5 metin kodlayıcı (models/text_encoders/t5xxl_fp8_e4m3fn.safetensors)")
    NAMES["clip_l"] = pick(clips, "clip_l") or miss.append("CLIP-L (models/text_encoders/clip_l.safetensors)")
    vaes = comfy_choices("VAELoader", "vae_name") or []
    NAMES["vae"] = pick([v for v in vaes if not v.startswith("tae") and "wan" not in v.lower()], "ae.safetensors", "flux", "ae") \
        or miss.append("FLUX VAE (models/vae/ae.safetensors)")
    if video:
        un = comfy_choices("UNETLoader", "unet_name") or []
        NAMES["wan"] = pick(un, "wan+t2v+1.3b", "wan+1.3b") or miss.append("Wan 2.1 modeli (models/diffusion_models/wan2.1_t2v_1.3B_fp16.safetensors)")
        cl = comfy_choices("CLIPLoader", "clip_name") or []
        NAMES["umt5"] = pick(cl, "umt5") or miss.append("UMT5 metin kodlayıcı (models/text_encoders/umt5_xxl_fp8_e4m3fn_scaled.safetensors)")
        NAMES["wanvae"] = pick(vaes, "wan") or miss.append("Wan VAE (models/vae/wan_2.1_vae.safetensors)")
    return miss


def flux_wf(prompt, w, h, seed):
    iw, ih = (1280, 720) if w > h else (720, 1280) if h > w else (1024, 1024)
    n = lambda c, i: {"class_type": c, "inputs": i}
    return {
        "1": n("UnetLoaderGGUF", {"unet_name": NAMES.get("unet") or "flux1-schnell-Q4_K_S.gguf"}),
        "2": n("DualCLIPLoader", {"clip_name1": NAMES.get("t5") or "t5xxl_fp8_e4m3fn.safetensors", "clip_name2": NAMES.get("clip_l") or "clip_l.safetensors", "type": "flux"}),
        "3": n("VAELoader", {"vae_name": NAMES.get("vae") or "ae.safetensors"}),
        "4": n("CLIPTextEncode", {"text": prompt, "clip": ["2", 0]}),
        "5": n("CLIPTextEncode", {"text": "", "clip": ["2", 0]}),
        "6": n("EmptySD3LatentImage", {"width": iw, "height": ih, "batch_size": 1}),
        "7": n("KSampler", {"model": ["1", 0], "seed": seed, "steps": 4, "cfg": 1.0, "sampler_name": "euler", "scheduler": "simple",
                            "positive": ["4", 0], "negative": ["5", 0], "latent_image": ["6", 0], "denoise": 1.0}),
        "8": n("VAEDecode", {"samples": ["7", 0], "vae": ["3", 0]}),
        "9": n("SaveImage", {"images": ["8", 0], "filename_prefix": "sozklip"}),
    }


def light_wf(prompt, w, h, seed, small=False):
    """SDXL Turbo: CPU ya da zayıf ekran kartı için."""
    b = (768, 432) if small else (1024, 576)
    iw, ih = b if w > h else b[::-1] if h > w else ((640, 640) if small else (896, 896))
    ck = NAMES.get("ckpt") or "DreamShaperXL_Turbo_v2_1.safetensors"
    steps, cfg, smp, sch = (6, 2.0, "dpmpp_sde", "karras") if "dreamshaper" in ck.lower() else (4, 1.0, "euler_ancestral", "normal")
    n = lambda c, i: {"class_type": c, "inputs": i}
    return {
        "1": n("CheckpointLoaderSimple", {"ckpt_name": ck}),
        "4": n("CLIPTextEncode", {"text": prompt, "clip": ["1", 1]}),
        "5": n("CLIPTextEncode", {"text": "text, letters, watermark, blurry, deformed, lowres", "clip": ["1", 1]}),
        "6": n("EmptyLatentImage", {"width": iw, "height": ih, "batch_size": 1}),
        "7": n("KSampler", {"model": ["1", 0], "seed": seed, "steps": steps, "cfg": cfg, "sampler_name": smp, "scheduler": sch,
                            "positive": ["4", 0], "negative": ["5", 0], "latent_image": ["6", 0], "denoise": 1.0}),
        "8": n("VAEDecode", {"samples": ["7", 0], "vae": ["1", 2]}),
        "9": n("SaveImage", {"images": ["8", 0], "filename_prefix": "sozklip"}),
    }


def wan_wf(prompt, landscape, seed):
    vw, vh = (832, 480) if landscape else (480, 832)
    n = lambda c, i: {"class_type": c, "inputs": i}
    return {
        "1": n("UNETLoader", {"unet_name": NAMES.get("wan") or "wan2.1_t2v_1.3B_fp16.safetensors", "weight_dtype": "default"}),
        "2": n("CLIPLoader", {"clip_name": NAMES.get("umt5") or "umt5_xxl_fp8_e4m3fn_scaled.safetensors", "type": "wan"}),
        "3": n("VAELoader", {"vae_name": NAMES.get("wanvae") or "wan_2.1_vae.safetensors"}),
        "4": n("CLIPTextEncode", {"text": prompt, "clip": ["2", 0]}),
        "5": n("CLIPTextEncode", {"text": "blurry, low quality, static, text, watermark, distorted", "clip": ["2", 0]}),
        "6": n("EmptyHunyuanLatentVideo", {"width": vw, "height": vh, "length": 33, "batch_size": 1}),
        "7": n("ModelSamplingSD3", {"model": ["1", 0], "shift": 8.0}),
        "8": n("KSampler", {"model": ["7", 0], "seed": seed, "steps": 20, "cfg": 6.0, "sampler_name": "uni_pc", "scheduler": "simple",
                            "positive": ["4", 0], "negative": ["5", 0], "latent_image": ["6", 0], "denoise": 1.0}),
        "9": n("VAEDecode", {"samples": ["8", 0], "vae": ["3", 0]}),
        "10": n("SaveImage", {"images": ["9", 0], "filename_prefix": "sozklip_wan"}),
    }


def ass_time(ms):
    ms = max(0, int(ms)); return "%d:%02d:%02d.%02d" % (ms // 3600000, ms // 60000 % 60, ms // 1000 % 60, ms // 10 % 100)


def write_ass(job, path):
    W, H = job["w"], job["h"]
    fs = int((W if H > W else H) * (0.064 if H > W else 0.068))
    head = f"""[Script Info]
ScriptType: v4.00+
PlayResX: {W}
PlayResY: {H}
WrapStyle: 0

[V4+ Styles]
Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
Style: K,Segoe UI Black,{fs},&H00FFFFFF,&H70FFFFFF,&H008B3DFF,&H96000000,-1,0,0,0,100,100,0,0,1,3,3,2,{W//14},{W//14},{int(H*(0.20 if H > W else 0.10))},1
Style: T,Segoe UI Black,{int(fs*1.5)},&H00FFFFFF,&H00FFFFFF,&H00FF4CB1,&H96000000,-1,0,0,0,100,100,0,0,1,4,0,5,{W//12},{W//12},0,1

[Events]
Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
"""
    ev = []
    lines = job.get("lines", [])
    first = lines[0]["s"] if lines else 10**9
    if job.get("title") and first > 2500:
        ev.append(f"Dialogue: 0,{ass_time(300)},{ass_time(min(first - 300, 6000))},T,,0,0,0,,{{\\fad(500,500)}}{job['title']}")
    if job.get("karaoke", True):
        for l in lines:
            words = l["t"].split()
            if not words:
                continue
            dur = max(300, l["e"] - l["s"]) // 10
            tot = sum(len(x) for x in words) or 1
            parts = "".join(f"{{\\kf{max(1, dur * len(w) // tot)}}}{w} " for w in words)
            ev.append(f"Dialogue: 0,{ass_time(l['s'] - 150)},{ass_time(l['e'] + 250)},K,,0,0,0,,{{\\fad(150,200)}}{parts.strip()}")
    Path(path).write_text(head + "\n".join(ev) + "\n", "utf-8-sig")


def ff(args, cwd):
    r = subprocess.run([ffmpeg_path(), "-y", "-hide_banner", "-loglevel", "error"] + args, cwd=cwd, capture_output=True, creationflags=NOWIN)
    if r.returncode != 0:
        raise RuntimeError("ffmpeg: " + r.stderr.decode("utf-8", "replace")[-400:])


_enc_cache = {}


ENCODERS = [  # ekran kartına göre ilk çalışan seçilir
    ("NVIDIA NVENC", ["-c:v", "h264_nvenc", "-preset", "p5", "-rc", "vbr", "-cq", "20", "-b:v", "0"]),
    ("AMD AMF", ["-c:v", "h264_amf", "-quality", "quality", "-rc", "cqp", "-qp_i", "20", "-qp_p", "22", "-qp_b", "24"]),
    ("Intel QSV", ["-c:v", "h264_qsv", "-preset", "medium", "-global_quality", "22"]),
]


def venc():
    if "v" not in _enc_cache:
        _enc_cache.update(name="İşlemci (x264)", v=["-c:v", "libx264", "-preset", "veryfast", "-crf", "20"])
        for name, args in ENCODERS:
            try:
                ff(["-f", "lavfi", "-i", "color=black:s=320x240:d=0.3", "-pix_fmt", "yuv420p"] + args + ["-f", "null", "-"], str(DATA))
                _enc_cache.update(name=name, v=args)
                break
            except Exception:
                pass
        log("kodlayıcı: " + _enc_cache["name"])
    return _enc_cache["v"]


MOTION = {
    "ZOOM_IN": ("min(1+0.15*on/{D},1.15)", "iw/2-(iw/zoom/2)", "ih/2-(ih/zoom/2)"),
    "ZOOM_OUT": ("max(1.15-0.15*on/{D},1)", "iw/2-(iw/zoom/2)", "ih/2-(ih/zoom/2)"),
    "PAN_LEFT": ("1.15", "(iw-iw/zoom)*(1-on/{D})", "ih/2-(ih/zoom/2)"),
    "PAN_RIGHT": ("1.15", "(iw-iw/zoom)*on/{D}", "ih/2-(ih/zoom/2)"),
    "PAN_UP": ("1.15", "iw/2-(iw/zoom/2)", "(ih-ih/zoom)*(1-on/{D})"),
    "PAN_DOWN": ("1.15", "iw/2-(iw/zoom/2)", "(ih-ih/zoom)*on/{D}"),
}
XF = 0.5


def render(job, d: Path):
    W, H, FPS = job["w"], job["h"], 30
    sc = job["scenes"]
    clips = []
    for i, s in enumerate(sc):
        dur = (s["e"] - s["s"]) / 1000 + (XF if i < len(sc) - 1 else 0)
        out = f"clip_{i:03d}.mp4"
        clips.append(out)
        if (d / out).exists():
            continue
        final_out, out = out, f"tmp_{out}"
        jupdate(job, step=f"Kurgu: sahne {i + 1}/{len(sc)}", stage="kurgu", cur=i, total=len(sc), progress=0.85 + 0.1 * i / len(sc))
        fr = d / f"frames_{i}"
        if fr.exists() and any(fr.iterdir()):
            ff(["-stream_loop", "-1", "-framerate", "16", "-i", f"frames_{i}/%04d.png", "-t", f"{dur:.3f}",
                "-vf", f"scale={W}:{H}:force_original_aspect_ratio=increase,crop={W}:{H},fps={FPS},format=yuv420p"] + venc() + [out], str(d))
        else:
            D = max(1, int(dur * FPS))
            z, x, y = (e.format(D=D) for e in MOTION.get(s.get("motion", "ZOOM_IN"), MOTION["ZOOM_IN"]))
            ff(["-i", f"scene_{i}.png",
                "-vf", f"scale={W*2}:{H*2}:force_original_aspect_ratio=increase,crop={W*2}:{H*2},"
                       f"zoompan=z='{z}':x='{x}':y='{y}':d={D}:s={W}x{H}:fps={FPS},format=yuv420p",
                "-frames:v", str(D)] + venc() + [out], str(d))
        (d / out).replace(d / final_out)
    jupdate(job, step="Kurgu: birleştirme, altyazı ve ses", progress=0.96)
    write_ass(job, d / "subs.ass")
    total = job["duration_ms"] / 1000
    inputs, fl, last = [], [], "[0:v]"
    for c in clips:
        inputs += ["-i", c]
    for i in range(1, len(clips)):
        off = sc[i]["s"] / 1000 - XF / 2
        fl.append(f"{last}[{i}:v]xfade=transition=fade:duration={XF}:offset={max(0.01, off):.3f}[x{i}]")
        last = f"[x{i}]"
    fl.append(f"{last}subtitles=subs.ass,fade=t=out:st={max(0, total - 1.2):.3f}:d=1.2,format=yuv420p[v]")
    (d / "graph.txt").write_text(";".join(fl), "utf-8")  # yalnız inceleme için
    # filtre doğrudan argüman olarak: tüm ffmpeg sürümlerinde aynı (eski/yeni -filter_complex_script farkı yok)
    ff(inputs + ["-i", "song.mp3", "-filter_complex", ";".join(fl), "-map", "[v]", "-map", f"{len(clips)}:a",
                 "-t", f"{total:.3f}", "-r", str(FPS)] + venc() + ["-c:a", "aac", "-b:a", "192k", "-movflags", "+faststart", "final_tmp.mp4"], str(d))
    (d / "final_tmp.mp4").replace(d / "final.mp4")


def run_job(job):
    d = jpath(job["id"])
    try:
        jupdate(job, status="running", error=None)
        if agent_up() and not (comfy_up() and lms_up()):
            try:
                agent("/start", {}, timeout=10)
            except Exception:
                pass
        # 1) istemler (Qwen / LM Studio)
        if not lms_up() and not (d / "plan.json").exists():
            for _ in range(30):
                if lms_up():
                    break
                time.sleep(2)
        if not (d / "plan.json").exists():
            jupdate(job, step="Sahne istemleri yazılıyor (LM Studio)", stage="istem", progress=0.02)
            plan = {"bible": "", "scenes": {}}
            try:
                mid, txt = llm_chat(job["plan_prompt"], job.get("llm_model", ""), on_step=lambda t: jupdate(job, step=t))
                o = clean_json(txt)
                plan["bible"] = o.get("bible", "")
                for k, s in enumerate(o.get("scenes", [])):
                    plan["scenes"][str(s.get("i", k))] = {"prompt": s.get("prompt", ""), "motion": str(s.get("motion", "")).upper()}
                job["engine"] = f"{mid} (LM Studio)"
            except Exception as e:
                job["engine"] = f"yedek istemler ({e})"[:120]
            jsave(d / "plan.json", plan)
        plan = jload(d / "plan.json", {"bible": "", "scenes": {}})
        for s in job["scenes"]:
            p = plan["scenes"].get(str(s["id"]), {})
            s["prompt"] = p.get("prompt") or s.get("fallback", "")
            if p.get("motion") in MOTION:
                s["motion"] = p["motion"]
        jwrite(job)
        # 2) görseller (ComfyUI FLUX) + isteğe bağlı Wan
        prof, dev = profile()
        video = bool(job.get("video")) and prof == "flux" and (dev or {}).get("video", True)
        job.update(profile=prof, device=" · ".join(x for x in ((dev or {}).get("name", ""), (dev or {}).get("engine", "")) if x))
        if job.get("video") and not video:
            job["note"] = "Bu ekran kartında sahne videosu çok yavaş olacağı için kapalı; görseller hareketli kurgulanıyor."
        need_gpu = any(not (d / f"scene_{i}.png").exists() or (video and not (d / f"frames_{i}").exists())
                       for i in range(len(job["scenes"])))
        if need_gpu and not comfy_up():
            jupdate(job, step="ComfyUI bekleniyor", progress=0.05)
            for _ in range(90):
                if comfy_up():
                    break
                time.sleep(2)
            else:
                raise RuntimeError("ComfyUI çalışmıyor. Bilgisayarda bir kullanıcı oturum açmış olmalı.")
            prof, dev = profile()
            video = video and prof == "flux" and (dev or {}).get("video", True)
            job.update(profile=prof, device=" · ".join(x for x in ((dev or {}).get("name", ""), (dev or {}).get("engine", "")) if x))
        miss = preflight(video, prof) if need_gpu else []
        if miss and agent_up():
            jupdate(job, step="Eksik dosyalar kuruluyor (indirme sürebilir)", stage="kurulum")
            try:
                agent("/setup" + ("?video=1" if video else ""), {}, timeout=10)
            except Exception:
                pass
            time.sleep(5)
            while True:
                try:
                    st = agent("/status", timeout=10)
                except Exception:
                    break
                if not st.get("busy"):
                    break
                dl = [f"{k} %{int(100 * v['done'] / v['total'])}" for k, v in st.get("downloads", {}).items() if v.get("total") and v.get("status") != "tamam"]
                jupdate(job, step="Kuruluyor: " + (", ".join(dl) or st.get("step", "")))
                time.sleep(5)
            for _ in range(60):
                if comfy_up():
                    break
                time.sleep(2)
            miss = preflight(video, prof)
        if miss and need_gpu:
            raise RuntimeError("Eksik: " + "; ".join(miss) + ". Telefonda Bilgisayar > Eksikleri kur'a bas, bitince bu işte Yeniden dene'ye bas.")
        n = len(job["scenes"])
        for i, s in enumerate(job["scenes"]):
            if job.get("cancel"):
                raise RuntimeError("iptal edildi")
            img = d / f"scene_{i}.png"
            full = ". ".join(x for x in [plan.get("bible", "")[:450], s["prompt"], "Style: " + job.get("style", ""),
                                          job.get("composition", ""), "single frame, no text, no letters, no watermark"] if x)
            if not img.exists():
                jupdate(job, step=f"Görsel {i + 1}/{n} ({'FLUX' if prof == 'flux' else 'SDXL Turbo'})", stage="görsel", cur=i, total=n, progress=0.08 + 0.6 * i / n)
                wf = flux_wf(full, job["w"], job["h"], 1000 + i) if prof == "flux" else \
                    light_wf(full, job["w"], job["h"], 1000 + i, small=(dev or {}).get("type") == "cpu")
                img.write_bytes(comfy_run(wf, "9")[0])
                jupdate(job, last_image=i, cur=i + 1)
            fr = d / f"frames_{i}"
            if video and not fr.exists():
                jupdate(job, step=f"Sahne videosu {i + 1}/{n} (Wan)", stage="video", cur=i, total=n, progress=0.08 + 0.75 * i / n)
                try:
                    frames = comfy_run(wan_wf(full, job["w"] >= job["h"], 1000 + i), "10")
                    fr.mkdir()
                    for k, b in enumerate(frames):
                        (fr / f"{k:04d}.png").write_bytes(b)
                except Exception as e:
                    log(f"wan hata sahne {i}: {e}")
        # 3) kurgu (ffmpeg, NVENC)
        jupdate(job, step="ffmpeg hazırlanıyor", progress=0.84)
        ensure_ffmpeg()
        render(job, d)
        jupdate(job, status="done", step="Hazır", progress=1.0, size=(d / "final.mp4").stat().st_size)
        for c in d.glob("clip_*.mp4"):
            c.unlink(missing_ok=True)
        log("iş bitti " + job["id"])
    except Exception as e:
        log("iş hata " + job["id"] + ": " + str(e))
        jupdate(job, status="cancelled" if job.get("cancel") else "error", error=str(e)[:3000],
                step="İptal edildi" if job.get("cancel") else "Durdu")


def job_worker():
    JOBS.mkdir(parents=True, exist_ok=True)
    # yarım kalanları yeniden kuyruğa al
    for jf in JOBS.glob("*/job.json"):
        j = jload(jf, None)
        if j and j.get("status") == "running":
            j["status"] = "queued"; jsave(jf, j)
    while True:
        nxt = None
        for jf in sorted(JOBS.glob("*/job.json"), key=lambda p: p.stat().st_mtime):
            j = jload(jf, None)
            if j and j.get("status") == "queued":
                nxt = j; break
        if nxt:
            run_job(nxt)
        else:
            _job_event.wait(10); _job_event.clear()


def jobs_list():
    out = []
    for jf in JOBS.glob("*/job.json"):
        j = jload(jf, None)
        if j:
            out.append({k: j.get(k) for k in ("id", "title", "status", "step", "progress", "error", "created", "updated", "size", "engine", "stage", "cur", "total", "last_image")})
    return sorted(out, key=lambda x: -(x.get("created") or 0))


def new_job(j, mp3: bytes):
    jid = time.strftime("%Y%m%d-%H%M%S") + "-" + secrets.token_hex(2)
    d = jpath(jid); d.mkdir(parents=True)
    (d / "song.mp3").write_bytes(mp3)
    j.update(id=jid, status="queued", step="Sırada", progress=0.0, created=time.time())
    jwrite(j); _job_event.set()
    log("yeni iş " + jid + " " + str(j.get("title")))
    return jid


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
    inst = jload(DATA / "version.json", {}).get("v", "0")
    try:  # internette daha yenisi varsa onu kur
        tag, url = latest_release()
        if vtuple(tag) > max(vtuple(VERSION), vtuple(inst)):
            new = DATA / "SozKlipSunucu.new.exe"
            new.unlink(missing_ok=True)
            if download(url, new) and new.stat().st_size > 5_000_000 and new.read_bytes()[:2] == b"MZ":
                if target.exists():
                    target.replace(DATA / "SozKlipSunucu.old.exe")
                new.replace(target); inst = tag
                log(f"kurulum: son sürüm {tag} indirildi")
    except Exception as e:
        log("kurulum: son sürüm denetlenemedi: " + str(e))
    if vtuple(inst) > vtuple(VERSION) and target.exists():
        log(f"kurulum: kurulu sürüm {inst} bu dosyadan ({VERSION}) yeni, korunuyor")
    elif EXE != target:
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
        subprocess.Popen([str(target), "--server"], creationflags=NOWIN | getattr(subprocess, "DETACHED_PROCESS", 0), env=own_env())
        ok = any(up(f"http://127.0.0.1:{PORT}/hello") or time.sleep(1) for _ in range(15))
    time.sleep(3)
    try:
        agent("/ping", timeout=3)
    except Exception:
        log("masaüstü yardımcısı doğrudan başlatılıyor")
        subprocess.Popen([str(target), "--desktop"], creationflags=getattr(subprocess, "DETACHED_PROCESS", 0), env=own_env())
    ip = lan_ip()
    log(f"kuruldu, çalışıyor={ok}, ip={ip}")
    if ok:
        msgbox(f"SözKlip Sunucu {jload(DATA / 'version.json', {}).get('v', VERSION)} kuruldu ve çalışıyor.\n\nBu bilgisayarın adresi: {ip}\n"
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
