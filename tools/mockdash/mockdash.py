#!/usr/bin/env python3
"""Mock Yamaha SDL dash (an SDL Core stand-in) for TracerPlay over TCP.

Implements just enough of the SDL protocol (v5 framing, BSON control payloads, RPC binary header
+ JSON) for sdl_android 5.8.0 to register, reach SdlManager.onStart, get HMI FULL and stream
H.264 over the NAV (video) service. Received video goes to video.h264 next to this script.

Run: python3 mockdash.py [--port 12345] [--full-after 3.0] [--out DIR] [--control-port 12346] [--mtu 131072]
"""
import argparse, json, os, socket, struct, sys, threading, time

FIDS = {65537: "SyncPData", 98305: "OnSyncPData", 65536: "EncodedSyncPData", 98304: "OnEncodedSyncPData", 0: "RESERVED", 1: "RegisterAppInterface", 2: "UnregisterAppInterface", 3: "SetGlobalProperties", 4: "ResetGlobalProperties", 5: "AddCommand", 6: "DeleteCommand", 7: "AddSubMenu", 8: "DeleteSubMenu", 9: "CreateInteractionChoiceSet", 10: "PerformInteraction", 11: "DeleteInteractionChoiceSet", 12: "Alert", 13: "Show", 14: "Speak", 15: "SetMediaClockTimer", 16: "PerformAudioPassThru", 17: "EndAudioPassThru", 18: "SubscribeButton", 19: "UnsubscribeButton", 20: "SubscribeVehicleData", 21: "UnsubscribeVehicleData", 22: "GetVehicleData", 23: "ReadDID", 24: "GetDTCs", 25: "ScrollableMessage", 26: "Slider", 27: "ShowConstantTBT", 28: "AlertManeuver", 29: "UpdateTurnList", 30: "ChangeRegistration", 31: "GenericResponse", 32: "PutFile", 33: "DeleteFile", 34: "ListFiles", 35: "SetAppIcon", 36: "SetDisplayLayout", 37: "DiagnosticMessage", 38: "SystemRequest", 39: "SendLocation", 40: "DialNumber", 41: "ButtonPress", 43: "GetInteriorVehicleData", 44: "SetInteriorVehicleData", 45: "GetWayPoints", 46: "SubscribeWayPoints", 47: "UnsubscribeWayPoints", 48: "GetSystemCapability", 49: "SendHapticData", 50: "SetCloudAppProperties", 51: "GetCloudAppProperties", 52: "PublishAppService", 53: "GetAppServiceData", 54: "GetFile", 55: "PerformAppServiceInteraction", 56: "UnpublishAppService", 57: "CancelInteraction", 58: "CloseApplication", 59: "ShowAppMenu", 60: "CreateWindow", 61: "DeleteWindow", 62: "GetInteriorVehicleDataConsent", 63: "ReleaseInteriorVehicleDataModule", 64: "SubtleAlert", 32768: "OnHMIStatus", 32769: "OnAppInterfaceUnregistered", 32770: "OnButtonEvent", 32771: "OnButtonPress", 32772: "OnVehicleData", 32773: "OnCommand", 32774: "OnTBTClientState", 32775: "OnDriverDistraction", 32776: "OnPermissionsChange", 32777: "OnAudioPassThru", 32778: "OnLanguageChange", 32779: "OnKeyboardInput", 32780: "OnTouchEvent", 32781: "OnSystemRequest", 32782: "OnHashChange", 32783: "OnInteriorVehicleData", 32784: "OnWayPointChange", 32785: "OnRCStatus", 32786: "OnAppServiceData", 32787: "OnSystemCapabilityUpdated", 32788: "OnSubtleAlertPressed", 32789: "OnUpdateFile", 32790: "OnUpdateSubMenu", 32791: "OnAppCapabilityUpdated"}

CONTROL, RPC, PCM, NAV, BULK = 0, 7, 10, 11, 15
SERVICE_NAMES = {0: "CONTROL", 7: "RPC", 10: "PCM", 11: "NAV(video)", 15: "BULK"}
W, H = 640, 360

def log(msg):
    line = time.strftime("%H:%M:%S.") + "%03d " % (int(time.time() * 1000) % 1000) + msg
    print(line, flush=True)
    with open(os.path.join(OUT, "mockdash.log"), "a") as f:
        f.write(line + "\n")

# ---- BSON (just the types SDL uses) ----

def bson_encode(d):
    body = b""
    for k, v in d.items():
        key = k.encode() + b"\0"
        if isinstance(v, bool):
            body += b"\x08" + key + (b"\x01" if v else b"\x00")
        elif isinstance(v, I64):
            body += b"\x12" + key + struct.pack("<q", int(v))
        elif isinstance(v, int):
            body += b"\x10" + key + struct.pack("<i", v)
        elif isinstance(v, float):
            body += b"\x01" + key + struct.pack("<d", v)
        elif isinstance(v, str):
            s = v.encode() + b"\0"
            body += b"\x02" + key + struct.pack("<i", len(s)) + s
        elif isinstance(v, list):
            body += b"\x04" + key + bson_encode({str(i): x for i, x in enumerate(v)})
        elif isinstance(v, dict):
            body += b"\x03" + key + bson_encode(v)
        else:
            raise TypeError(type(v))
    return struct.pack("<i", len(body) + 5) + body + b"\0"

class I64(int):
    pass

def bson_decode(b, as_list=False):
    out, i = {}, 4
    end = struct.unpack_from("<i", b, 0)[0] - 1
    while i < end:
        t = b[i]; i += 1
        j = b.index(b"\0", i); k = b[i:j].decode(); i = j + 1
        if t == 0x10: v = struct.unpack_from("<i", b, i)[0]; i += 4
        elif t == 0x12: v = struct.unpack_from("<q", b, i)[0]; i += 8
        elif t == 0x01: v = struct.unpack_from("<d", b, i)[0]; i += 8
        elif t == 0x08: v = b[i] == 1; i += 1
        elif t == 0x02:
            n = struct.unpack_from("<i", b, i)[0]; v = b[i + 4:i + 4 + n - 1].decode(); i += 4 + n
        elif t in (0x03, 0x04):
            n = struct.unpack_from("<i", b, i)[0]; v = bson_decode(b[i:i + n], t == 0x04); i += n
        else:
            raise ValueError("bson type %#x" % t)
        out[k] = v
    return list(out.values()) if as_list else out

# ---- capabilities ----

BUTTONS = ["OK", "SEEKLEFT", "SEEKRIGHT", "TUNEUP", "TUNEDOWN", "PRESET_0", "PRESET_1", "PRESET_2",
           "PRESET_3", "PRESET_4", "PRESET_5", "PRESET_6", "CUSTOM_BUTTON", "SEARCH"]

VIDEO_CAP = {
    "preferredResolution": {"resolutionWidth": W, "resolutionHeight": H},
    "maxBitrate": 4000,
    "supportedFormats": [{"protocol": "RAW", "codec": "H264"}],
    "hapticSpatialDataSupported": False,
    "diagonalScreenSize": 7.0,
    "pixelPerInch": 105.0,
    "scale": 1.0,
}

def display_caps():
    return {
        "displayType": "SDL_GENERIC", "displayName": "MockYamahaDash",
        "textFields": [{"name": n, "characterSet": "UTF_8", "width": 500, "rows": 1}
                       for n in ("mainField1", "mainField2", "statusBar", "alertText1")],
        "imageFields": [],
        "mediaClockFormats": ["CLOCK1"],
        "graphicSupported": True,
        "templatesAvailable": ["NAV_FULLSCREEN_MAP", "DEFAULT"],
        "screenParams": {"resolution": {"resolutionWidth": W, "resolutionHeight": H},
                         "touchEventAvailable": {"pressAvailable": False, "multiTouchAvailable": False,
                                                 "doublePressAvailable": False}},
        "numCustomPresetsAvailable": 7,
    }

def rai_response():
    return {
        "success": True, "resultCode": "SUCCESS",
        "syncMsgVersion": {"majorVersion": 7, "minorVersion": 1, "patchVersion": 0},
        "sdlMsgVersion": {"majorVersion": 7, "minorVersion": 1, "patchVersion": 0},
        "language": "EN-US", "hmiDisplayLanguage": "EN-US",
        "displayCapabilities": display_caps(),
        "buttonCapabilities": [{"name": b, "shortPressAvailable": True, "longPressAvailable": True,
                                "upDownAvailable": True} for b in BUTTONS],
        "softButtonCapabilities": [],
        "presetBankCapabilities": {"onScreenPresetsAvailable": False},
        "hmiZoneCapabilities": ["FRONT"],
        "speechCapabilities": ["TEXT"],
        "prerecordedSpeech": [],
        "vrCapabilities": [],
        "audioPassThruCapabilities": [],
        "pcmStreamCapabilities": {"samplingRate": "16KHZ", "bitsPerSample": "16_BIT", "audioType": "PCM"},
        "vehicleType": {"make": "Yamaha", "model": "MockTracer", "modelYear": "2026", "trim": "mock"},
        "supportedDiagModes": [],
        "hmiCapabilities": {"navigation": True, "phoneCall": False, "videoStreaming": True,
                            "remoteControl": False, "appServices": False, "displays": True,
                            "seatLocation": False, "driverDistraction": False},
        "sdlVersion": "8.0.0",
        "iconResumed": False,
    }

ALL_LEVELS = ["BACKGROUND", "FULL", "LIMITED", "NONE"]

def permissions():
    names = [n for n in FIDS.values() if n[0].isupper()]
    return {"permissionItem": [{"rpcName": n, "hmiPermissions": {"allowed": ALL_LEVELS, "userDisallowed": []},
                                "parameterPermissions": {"allowed": [], "userDisallowed": []}} for n in names],
            "requireEncryption": False}

def response_extras(name, params):
    if name == "RegisterAppInterface":
        return rai_response()
    if name == "ListFiles":
        return {"filenames": [], "spaceAvailable": 100000000}
    if name == "PutFile":
        return {"spaceAvailable": 100000000}
    if name == "DeleteFile":
        return {"spaceAvailable": 100000000}
    if name == "GetSystemCapability":
        t = params.get("systemCapabilityType")
        cap = {"systemCapabilityType": t}
        if t == "VIDEO_STREAMING":
            cap["videoStreamingCapability"] = VIDEO_CAP
        elif t == "DISPLAYS":
            cap["displayCapabilities"] = [{"displayName": "MockYamahaDash", "windowTypeSupported": [
                {"type": "MAIN", "maximumNumberOfWindows": 1}], "windowCapabilities": [{
                    "windowID": 0, "textFields": display_caps()["textFields"], "imageFields": [],
                    "templatesAvailable": ["NAV_FULLSCREEN_MAP", "DEFAULT"], "buttonCapabilities": [],
                    "softButtonCapabilities": []}]}]
        elif t == "NAVIGATION":
            cap["navigationCapability"] = {"sendLocationEnabled": False, "getWayPointsEnabled": False}
        else:
            return {"success": False, "resultCode": "UNSUPPORTED_RESOURCE"}
        return {"systemCapability": cap}
    if name == "SetDisplayLayout":
        return {"displayCapabilities": display_caps(), "buttonCapabilities": [], "softButtonCapabilities": [],
                "presetBankCapabilities": {"onScreenPresetsAvailable": False}}
    return {}

# ---- one connection ----

class Session:
    def __init__(self, conn, addr):
        self.conn, self.addr = conn, addr
        self.lock = threading.Lock()
        self.msg_id = 100
        self.corr = 65000
        self.session_id = 1
        self.version = 5
        self.multi = {}  # (service, msgId) -> [expected, bytearray]
        self.video_bytes = 0
        self.video_frames = 0
        self.video_file = None
        self.frames_file = None  # arrival time and size of each video message, for latency
        self.rpc_counts = {}
        self.registered = False
        global CURRENT
        CURRENT = self

    # framing
    def send_frame(self, frame_type, service, info, payload=b"", msg_id=None, version=None):
        v = version or self.version
        if msg_id is None:
            self.msg_id += 1
            msg_id = self.msg_id
        hdr = bytes([(v << 4) | frame_type, service, info, self.session_id]) + struct.pack(">I", len(payload))
        if v > 1:
            hdr += struct.pack(">I", msg_id)
        with self.lock:
            self.conn.sendall(hdr + payload)

    def send_rpc(self, rpc_type, fid, corr, params, bulk=b""):
        js = json.dumps(params).encode()
        payload = struct.pack(">III", (rpc_type << 28) | fid, corr, len(js)) + js + bulk
        self.send_frame(1, RPC, 0, payload)

    def notify(self, name, params):
        fid = next(k for k, v in FIDS.items() if v == name)
        self.corr += 1
        log("-> notification %s %s" % (name, json.dumps(params)[:200]))
        self.send_rpc(2, fid, 0, params)

    def hmi(self, level, video=None):
        # The real Yamaha dash sends {systemContext, hmiLevel, audioStreamingState} and no videoStreamingState.
        params = {"hmiLevel": level, "audioStreamingState": "AUDIBLE" if level == "FULL" else "NOT_AUDIBLE",
                  "systemContext": "MAIN"}
        if video:
            params["videoStreamingState"] = video
        self.notify("OnHMIStatus", params)

    def recv_exact(self, n):
        buf = bytearray()
        while len(buf) < n:
            chunk = self.conn.recv(n - len(buf))
            if not chunk:
                raise EOFError
            buf += chunk
        return bytes(buf)

    def run(self):
        log("connection from %s:%d" % self.addr)
        try:
            while True:
                b0 = self.recv_exact(8)
                ver = b0[0] >> 4
                enc = bool(b0[0] & 8)
                ftype = b0[0] & 7
                service, info, sid = b0[1], b0[2], b0[3]
                size = struct.unpack(">I", b0[4:8])[0]
                msg_id = struct.unpack(">I", self.recv_exact(4))[0] if ver > 1 else 0
                payload = self.recv_exact(size) if size else b""
                self.on_frame(ver, enc, ftype, service, info, sid, msg_id, payload)
        except (EOFError, ConnectionResetError, OSError) as e:
            log("connection closed (%s)" % (e.__class__.__name__))
        finally:
            self.finish()

    def on_frame(self, ver, enc, ftype, service, info, sid, msg_id, payload):
        if ftype == 0:
            return self.on_control(ver, service, info, sid, msg_id, payload)
        if ftype == 1:
            return self.on_message(service, payload)
        key = (service, msg_id)
        if ftype == 2:
            total, count = struct.unpack(">II", payload[:8])
            self.multi[key] = [total, bytearray()]
            return
        if ftype == 3:
            ent = self.multi.get(key)
            if ent is None:
                log("consecutive frame without first frame (service %d msg %d)" % (service, msg_id))
                return
            ent[1] += payload
            if info == 0:
                del self.multi[key]
                if len(ent[1]) != ent[0]:
                    log("multi-frame size mismatch: expected %d got %d" % (ent[0], len(ent[1])))
                self.on_message(service, bytes(ent[1]))

    def on_control(self, ver, service, info, sid, msg_id, payload):
        sname = SERVICE_NAMES.get(service, str(service))
        if info == 0x00:  # heartbeat
            log("<- heartbeat; -> heartbeat ACK")
            self.send_frame(0, CONTROL, 0xFF, b"", msg_id)
            return
        if info == 0xFF:
            return
        params = {}
        if payload:
            try:
                params = bson_decode(payload)
            except Exception:
                params = {"raw": payload.hex()}
        if info == 0x01:  # StartService
            log("<- StartService %s (header v%d, encrypted=%s) params=%s" % (sname, ver, bool(ver and False), params))
            if service == RPC:
                ack = {"protocolVersion": "5.4.0", "mtu": I64(ARGS.mtu), "hashId": 0x1D2C3B4A,
                       "secondaryTransports": [], "audioServiceTransports": [1], "videoServiceTransports": [1]}
            elif service == NAV:
                ack = {"mtu": I64(ARGS.mtu), "width": int(params.get("width", W)), "height": int(params.get("height", H)),
                       "videoCodec": params.get("videoCodec", "H264"), "videoProtocol": params.get("videoProtocol", "RAW")}
                if ack["videoProtocol"] != "RAW":
                    log("NOTE: app asked for video protocol %s; accepting it" % ack["videoProtocol"])
                self.video_file = open(os.path.join(OUT, "video.h264"), "wb")
                self.frames_file = open(os.path.join(OUT, "frames.tsv"), "w")
                self.video_proto = ack["videoProtocol"]
            else:
                ack = {"mtu": I64(ARGS.mtu)}
            log("-> StartServiceACK %s %s" % (sname, ack))
            self.send_frame(0, service, 0x02, bson_encode(ack), msg_id, version=5)
        elif info == 0x04:  # EndService
            log("<- EndService %s params=%s; -> EndServiceACK" % (sname, params))
            self.send_frame(0, service, 0x05, b"", msg_id)
            if service == NAV and self.video_file:
                self.video_file.close(); self.video_file = None
            if service == NAV and self.frames_file:
                self.frames_file.close(); self.frames_file = None
        elif info == 0x07:
            log("<- RegisterSecondaryTransport (NAK)")
            self.send_frame(0, CONTROL, 0x09, b"", msg_id)
        else:
            log("<- control frame %#x on %s params=%s (ignored)" % (info, sname, params))

    def on_message(self, service, data):
        if service == NAV:
            self.video_frames += 1
            if self.video_bytes == 0:
                log("<- first video payload (%d bytes)" % len(data))
            self.video_bytes += len(data)
            if self.video_file:
                self.video_file.write(data)
                self.video_file.flush()
                self.frames_file.write("%.4f\t%d\n" % (time.monotonic(), len(data)))
                self.frames_file.flush()
                if self.video_frames % 60 == 0:
                    log("video: %d messages, %d bytes so far" % (self.video_frames, self.video_bytes))
            return
        if service != RPC and service != BULK:
            log("<- %d bytes on service %d (ignored)" % (len(data), service))
            return
        word, corr, jlen = struct.unpack(">III", data[:12])
        rtype, fid = word >> 28, word & 0x0FFFFFFF
        name = FIDS.get(fid, "fid%d" % fid)
        params = json.loads(data[12:12 + jlen] or b"{}")
        bulk = data[12 + jlen:]
        self.rpc_counts[name] = self.rpc_counts.get(name, 0) + 1
        kind = {0: "request", 1: "response", 2: "notification"}.get(rtype, str(rtype))
        brief = json.dumps(params)
        log("<- RPC %s %s corr=%d %s%s" % (kind, name, corr, brief[:300], " +%d bulk" % len(bulk) if bulk else ""))
        if rtype != 0:
            return
        resp = {"success": True, "resultCode": "SUCCESS"}
        resp.update(response_extras(name, params))
        log("-> response %s %s" % (name, resp.get("resultCode")))
        self.send_rpc(1, fid, corr, resp)
        if name == "RegisterAppInterface":
            self.registered = True
            log("registered app %r id=%r types=%r" % (params.get("appName"), params.get("fullAppID") or params.get("appID"),
                                                     params.get("appHMIType")))
            self.hmi("NONE")
            self.notify("OnPermissionsChange", permissions())
            threading.Timer(ARGS.full_after, self.go_full).start()
        elif name == "UnregisterAppInterface":
            self.registered = False

    def press(self, name, mode="SHORT", hold_ms=0):
        """One joystick press the way a dash sends it: button down, button up after [hold_ms] (a finger
        stays on a short press for a moment), then the press. Each press goes to presses.tsv."""
        base = {"buttonName": name, "customButtonID": 0}
        with open(os.path.join(OUT, "presses.tsv"), "a") as f:
            f.write("%.4f\t%s\t%s\t%d\n" % (time.monotonic(), name, mode, hold_ms))
        self.notify("OnButtonEvent", dict(base, buttonEventMode="BUTTONDOWN"))
        if mode == "LONG":
            time.sleep(1.2)
        elif hold_ms:
            time.sleep(hold_ms / 1000.0)
        self.notify("OnButtonEvent", dict(base, buttonEventMode="BUTTONUP"))
        self.notify("OnButtonPress", dict(base, buttonPressMode=mode))

    def go_full(self):
        if not self.registered:
            return
        log("dash: the rider opens the navigation app -> HMI FULL")
        try:
            self.hmi("FULL")
        except OSError as e:
            log("could not send FULL: %s" % e)

    def finish(self):
        if self.video_file:
            self.video_file.close()
        if self.frames_file:
            self.frames_file.close()
        log("session summary: RPCs=%s video messages=%d video bytes=%d" % (self.rpc_counts, self.video_frames, self.video_bytes))
        try:
            self.conn.close()
        except OSError:
            pass

CURRENT = None

def control(port):
    """Joystick control on 127.0.0.1:<port>, one command per line:
    `press NAME [SHORT|LONG] [HOLD_MS]`, `storm COUNT GAP_SECONDS [NAME ...]` (presses cycled through the names),
    `hmi LEVEL` (OnHMIStatus), or `drop` (close the dash connection)."""
    srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind(("127.0.0.1", port))
    srv.listen(2)
    while True:
        conn, _ = srv.accept()
        try:
            serve_control(conn)
        except OSError as e:  # the client went away mid-command: keep serving the next one
            log("control: client gone (%s)" % e)
        finally:
            conn.close()

def serve_control(conn):
        for line in conn.makefile():
            parts = line.split()
            if not parts:
                continue
            s = CURRENT
            if s is None or not s.registered:
                conn.sendall(b"no registered session\n")
                continue
            try:
                if parts[0] == "press":
                    s.press(parts[1], parts[2] if len(parts) > 2 else "SHORT", int(parts[3]) if len(parts) > 3 else 0)
                elif parts[0] == "hmi":
                    # The rider leaves or reopens the app on the dash: `hmi NONE|BACKGROUND|LIMITED|FULL`.
                    log("dash: HMI %s (control port)" % parts[1])
                    s.hmi(parts[1])
                elif parts[0] == "drop":
                    # The dash goes away mid-session (ignition off, link lost): close the socket.
                    log("dash: dropping the connection (control port)")
                    s.conn.shutdown(socket.SHUT_RDWR)
                elif parts[0] == "storm":
                    count, gap = int(parts[1]), float(parts[2])
                    names = parts[3:] or ["SEEKRIGHT", "SEEKRIGHT", "TUNEDOWN", "SEEKLEFT", "TUNEUP"]
                    log("joystick storm: %d presses every %.2f s over %s" % (count, gap, names))
                    for i in range(count):
                        s.press(names[i % len(names)])
                        time.sleep(gap)
                conn.sendall(b"ok\n")
            except OSError as e:
                conn.sendall(("failed: %s\n" % e).encode())

def main():
    global OUT, ARGS
    ap = argparse.ArgumentParser()
    ap.add_argument("--port", type=int, default=12345)
    ap.add_argument("--full-after", type=float, default=3.0)
    ap.add_argument("--out", default=os.path.dirname(os.path.abspath(__file__)))
    ap.add_argument("--control-port", type=int, default=12346)
    ap.add_argument("--mtu", type=int, default=131072, help="MTU given in every StartServiceACK")
    ARGS = ap.parse_args()
    threading.Thread(target=control, args=(ARGS.control_port,), daemon=True).start()
    OUT = ARGS.out
    srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind(("0.0.0.0", ARGS.port))
    srv.listen(4)
    log("mock dash listening on 0.0.0.0:%d" % ARGS.port)
    while True:
        conn, addr = srv.accept()
        conn.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        threading.Thread(target=Session(conn, addr).run, daemon=True).start()

if __name__ == "__main__":
    main()
