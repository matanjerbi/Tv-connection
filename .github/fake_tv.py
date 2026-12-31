"""A pretend TV for the emulator: keeps a playback clock, and pulls the movie and subtitles like a real one."""
import http.server, re, subprocess, time, html, urllib.request
S = dict(state="NO_MEDIA_PRESENT", pos=0.0, at=0.0, dur=0, vol=10)
def now(): return S["pos"] + (time.time() - S["at"] if S["state"] == "PLAYING" else 0)
def t(s): s = int(s); return f"{s//3600:02}:{s//60%60:02}:{s%60:02}"
def note(m): open("smoke/tv.txt", "a").write(m + "\n")
def pull(url, what):
    port, path = re.match(r"http://[^:]+:(\d+)(/.*)", url).groups()
    subprocess.run(["adb", "forward", "tcp:18000", "tcp:" + port], check=True)
    try: note(f"PULL {what} {len(urllib.request.urlopen('http://127.0.0.1:18000' + path, timeout=10).read())}")
    except Exception as e: note(f"PULL {what} FAILED {e}")
class H(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def out(self, s):
        b = s.encode(); self.send_response(200); self.send_header("Content-Length", str(len(b))); self.end_headers(); self.wfile.write(b)
    def do_GET(self):
        self.out("<root><device><friendlyName>Hisense test</friendlyName><UDN>uuid:fake</UDN><serviceList>" + "".join(
            f"<service><serviceType>urn:schemas-upnp-org:service:{n}:1</serviceType><controlURL>/c</controlURL></service>" for n in ("AVTransport", "RenderingControl")) + "</serviceList></device></root>")
    def do_POST(self):
        b = self.rfile.read(int(self.headers["Content-Length"])).decode(); a = self.headers["SOAPAction"].split("#")[1].strip('"'); r = ""
        g = lambda n: html.unescape((re.search(f"<{n}>(.*?)</{n}>", b, re.S) or [0, ""])[1])
        if S["state"] == "PLAYING" and S["dur"] and now() >= S["dur"]: S.update(pos=S["dur"], state="STOPPED"); note("END")
        if a == "SetAVTransportURI":
            m = g("CurrentURIMetaData"); d = re.search(r'duration="(\d+):(\d+):(\d+)', m)
            S.update(state="STOPPED", pos=0, dur=sum(int(x) * k for x, k in zip(d.groups(), (3600, 60, 1))) if d else 0)
            note("LOAD " + re.search("<dc:title>(.*?)<", m)[1]); pull(g("CurrentURI"), "movie")
            c = re.search("<sec:CaptionInfoEx[^>]*>(.*?)<", m)
            if c: pull(html.unescape(c[1]), "subtitles")
        elif a == "Play": S.update(state="PLAYING", at=time.time()); note("PLAY")
        elif a == "Pause": S.update(pos=now(), state="PAUSED_PLAYBACK"); note("PAUSE")
        elif a == "Stop": S.update(pos=0, state="STOPPED")
        elif a == "Seek": h = g("Target").split(":"); S.update(pos=int(h[0]) * 3600 + int(h[1]) * 60 + float(h[2]), at=time.time()); note("SEEK " + g("Target"))
        elif a == "GetTransportInfo": r = f"<CurrentTransportState>{S['state']}</CurrentTransportState>"
        elif a == "GetPositionInfo": r = f"<TrackDuration>{t(S['dur'])}</TrackDuration><RelTime>{t(now())}</RelTime>"
        elif a == "GetVolume": r = f"<CurrentVolume>{S['vol']}</CurrentVolume>"
        elif a == "SetVolume": S["vol"] = int(g("DesiredVolume")); note(f"VOLUME {S['vol']}")
        self.out(f"<e>{r}</e>")
http.server.ThreadingHTTPServer(("0.0.0.0", 8899), H).serve_forever()
