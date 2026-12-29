package com.medicamall.scope;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.util.Base64;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.EnumMap;
import java.util.Map;

/**
 * The patient's file on the doctor's phone, over the clinic Wi-Fi.
 * The box shows a QR code; the phone opens a page served from here where the doctor sees and downloads
 * the patient's photos and videos, edits the patient's details and diagnosis, and signs with a finger.
 * Saving sends the data back into the patient's file on the box.
 *
 * Access: only devices on the same network, only with the random token in the QR link, and only while the
 * QR session is open (it closes after {@link #TTL_MS} without use, when another patient's QR is opened, or from the box).
 */
class PatientQrServer extends Thread {

    static final int PORT = 8091;
    static final long TTL_MS = 30 * 60 * 1000;
    private static final int MAX_BODY = 2 * 1024 * 1024;

    interface Host {
        /** A file of this session by its id (sent from the exam page), or null. */
        File file(String id);
        String mime(String id);
        /** The doctor pressed «حفظ» on the phone: JSON with the patient fields and the signature. */
        void onSave(String json);
        /** A remote-control command from the phone ({a:'click'|'step', id, d}); returns the exam screen's state as JSON. */
        String onCmd(String json);
        /** Plain-text support info (version, FPS, home screen, recent app log). */
        String diag();
    }

    private final Host host;
    private final String token;
    private volatile JSONObject patient;   // {name, age, sex, phone, notes, doctor, sign, files:[{id,name,type,mime}]}
    private volatile boolean running;
    private ServerSocket server;
    private volatile long lastUsed = System.currentTimeMillis();

    PatientQrServer(Host host, JSONObject patient) {
        super("MedicaMall-PatientQR");
        this.host = host;
        this.patient = patient;
        byte[] b = new byte[16];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        this.token = sb.toString();
    }

    String token() { return token; }

    boolean isRunning() { return running && System.currentTimeMillis() - lastUsed < TTL_MS; }

    void update(JSONObject p) { patient = p; }

    boolean startServer() {
        try {
            server = new ServerSocket();
            server.setReuseAddress(true);
            server.bind(new java.net.InetSocketAddress(PORT));
            running = true;
            start();
            return true;
        } catch (Exception e) {
            running = false;
            try { if (server != null) server.close(); } catch (Exception ignored) { }
            return false;
        }
    }

    void stopServer() {
        running = false;
        try { if (server != null) server.close(); } catch (Exception ignored) { }
        interrupt();
    }

    @Override
    public void run() {
        while (running) {
            try {
                Socket s = server.accept();
                if (!isRunning()) { try { s.close(); } catch (Exception ignored) { } stopServer(); break; }
                s.setSoTimeout(20000);
                new Thread(() -> handle(s), "MedicaMall-PatientQR-Client").start();
            } catch (Exception e) {
                break;
            }
        }
        running = false;
    }

    // ---------------------------------------------------------------- HTTP

    private void handle(Socket socket) {
        try (Socket s = socket) {
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            String line = readLine(in);
            if (line == null) return;
            String[] parts = line.split(" ");
            if (parts.length < 2) return;
            String method = parts[0], path = parts[1];
            int len = 0;
            String h;
            while ((h = readLine(in)) != null && !h.isEmpty()) {
                int c = h.indexOf(':');
                if (c > 0 && h.substring(0, c).trim().equalsIgnoreCase("content-length")) {
                    try { len = Integer.parseInt(h.substring(c + 1).trim()); } catch (Exception ignored) { }
                }
            }
            String prefix = "/p/" + token;
            if (!path.equals(prefix) && !path.startsWith(prefix + "/") && !path.startsWith(prefix + "?")) {
                send(out, 404, "text/plain; charset=utf-8", "الرابط انتهى. اعمل QR جديد من الجهاز.".getBytes(StandardCharsets.UTF_8));
                return;
            }
            lastUsed = System.currentTimeMillis(); // the link stays open while the phone is in use
            String rest = path.substring(prefix.length());
            int q = rest.indexOf('?');
            if (q >= 0) rest = rest.substring(0, q);

            if ("POST".equals(method) && rest.equals("/save")) {
                if (len <= 0 || len > MAX_BODY) { send(out, 413, "text/plain", "too large".getBytes()); return; }
                byte[] body = new byte[len];
                int r = 0;
                while (r < len) { int n = in.read(body, r, len - r); if (n < 0) break; r += n; }
                String json = new String(body, 0, r, StandardCharsets.UTF_8);
                new JSONObject(json); // validate
                host.onSave(json);
                send(out, 200, "application/json", "{\"ok\":true}".getBytes());
            } else if ("POST".equals(method) && rest.equals("/cmd")) {
                if (len <= 0 || len > 4096) { send(out, 413, "text/plain", "too large".getBytes()); return; }
                byte[] body = new byte[len];
                int r = 0;
                while (r < len) { int n = in.read(body, r, len - r); if (n < 0) break; r += n; }
                String json = new String(body, 0, r, StandardCharsets.UTF_8);
                new JSONObject(json); // validate
                send(out, 200, "application/json; charset=utf-8", host.onCmd(json).getBytes(StandardCharsets.UTF_8));
            } else if (rest.equals("/diag")) {
                send(out, 200, "text/plain; charset=utf-8", host.diag().getBytes(StandardCharsets.UTF_8));
            } else if (rest.equals("/data.json")) {
                send(out, 200, "application/json; charset=utf-8", patient.toString().getBytes(StandardCharsets.UTF_8));
            } else if (rest.startsWith("/f/")) {
                serveFile(out, rest.substring(3));
            } else {
                send(out, 200, "text/html; charset=utf-8", PAGE.getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) { }
    }

    private void serveFile(OutputStream out, String idAndName) throws Exception {
        String id = idAndName;
        int sl = id.indexOf('/');
        if (sl >= 0) id = id.substring(0, sl);
        // only files that belong to this QR session
        boolean listed = false;
        JSONArray files = patient.optJSONArray("files");
        if (files != null) for (int i = 0; i < files.length(); i++) {
            if (id.equals(files.getJSONObject(i).optString("id"))) { listed = true; break; }
        }
        File f = listed ? host.file(id) : null;
        if (f == null || !f.isFile()) { send(out, 404, "text/plain", "not found".getBytes()); return; }
        String mime = host.mime(id);
        String head = "HTTP/1.1 200 OK\r\nContent-Type: " + (mime == null || mime.isEmpty() ? "application/octet-stream" : mime)
                + "\r\nContent-Length: " + f.length() + "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.US_ASCII));
        try (InputStream fin = new FileInputStream(f)) {
            byte[] b = new byte[64 * 1024];
            int n;
            while ((n = fin.read(b)) > 0) out.write(b, 0, n);
        }
        out.flush();
    }

    private static void send(OutputStream out, int code, String type, byte[] body) throws Exception {
        String head = "HTTP/1.1 " + code + (code == 200 ? " OK" : " Error") + "\r\nContent-Type: " + type
                + "\r\nContent-Length: " + body.length + "\r\nCache-Control: no-store\r\nX-Robots-Tag: noindex\r\n"
                + "Referrer-Policy: no-referrer\r\nConnection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
    }

    private static String readLine(InputStream in) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (int i = 0; i < 8192; i++) {
            int c = in.read();
            if (c < 0) return b.size() == 0 ? null : b.toString("UTF-8");
            if (c == '\n') break;
            if (c != '\r') b.write(c);
        }
        return b.toString("UTF-8");
    }

    // ---------------------------------------------------------------- QR picture

    static String qrDataUrl(String text, int size) {
        try {
            Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
            hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
            hints.put(EncodeHintType.MARGIN, 2);
            BitMatrix m = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints);
            int w = m.getWidth(), h = m.getHeight();
            int[] px = new int[w * h];
            for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) px[y * w + x] = m.get(x, y) ? Color.BLACK : Color.WHITE;
            Bitmap bmp = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.PNG, 100, bos);
            return "data:image/png;base64," + Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
        } catch (Throwable t) {
            return null;
        }
    }

    // ---------------------------------------------------------------- phone page

    private static final String PAGE = "<!doctype html><html lang='ar' dir='rtl'><head><meta charset='utf-8'>"
            + "<meta name='viewport' content='width=device-width,initial-scale=1'><meta name='robots' content='noindex'>"
            + "<title>ملف المريض • Medica Mall</title><style>"
            + "*{box-sizing:border-box}body{margin:0;font:16px/1.5 system-ui,-apple-system,'Segoe UI',Tahoma,sans-serif;background:#eef4fa;color:#14324f}"
            + "header{background:linear-gradient(90deg,#0a4f95,#1488d8);color:#fff;padding:14px 16px}header b{font-size:18px}header small{display:block;opacity:.85}"
            + "main{padding:12px 16px 40px;max-width:720px;margin:0 auto}.card{background:#fff;border-radius:14px;padding:14px;margin:12px 0;box-shadow:0 2px 8px rgba(10,63,125,.08)}"
            + "h2{font-size:16px;margin:0 0 10px}label{display:block;font-size:13px;font-weight:700;margin:10px 0 4px;color:#2b4a66}"
            + "input,select,textarea{width:100%;font:inherit;padding:10px 12px;border:1px solid #cddcec;border-radius:10px;background:#f9fcff}"
            + "textarea{min-height:110px}.row{display:grid;grid-template-columns:1fr 1fr;gap:10px}"
            + ".gal{display:grid;grid-template-columns:repeat(3,1fr);gap:6px}.gal a{position:relative;display:block;aspect-ratio:1;border-radius:10px;overflow:hidden;background:#05080d}"
            + ".gal img,.gal video{width:100%;height:100%;object-fit:cover}.gal span{position:absolute;bottom:4px;left:4px;background:rgba(0,0,0,.6);color:#fff;font-size:11px;padding:1px 6px;border-radius:6px}"
            + "button,.btn{display:block;width:100%;font:inherit;font-weight:800;border:0;border-radius:12px;padding:13px;margin-top:10px;background:#116eb5;color:#fff;text-align:center;text-decoration:none}"
            + ".wa{background:#25d366}.ghost{background:#e6f0fa;color:#0a3f7d}canvas{width:100%;height:170px;background:#fff;border:2px dashed #b9cfe4;border-radius:12px;touch-action:none}"
            + ".ctl{display:grid;grid-template-columns:repeat(3,1fr);gap:8px}.ctl button{margin:0;padding:12px 4px;font-size:14px}.big2{display:grid;grid-template-columns:1fr 1fr;gap:8px}.big2 button{margin:0;padding:16px;font-size:17px}.red{background:#d32f2f}"
            + ".sl{display:grid;grid-template-columns:52px 1fr 52px;align-items:center;gap:8px;margin:8px 0}.sl button{margin:0;padding:10px 0;font-size:22px;line-height:1}.sl div{text-align:center;font-size:14px;font-weight:700;color:#2b4a66}.sl b{display:block;font-size:18px;color:#0a3f7d}.on{background:#ffc233!important;color:#0a3f7d!important}"
            + ".top3{display:grid;grid-template-columns:1fr 1fr;gap:8px}.top3 button{margin:0;padding:14px 4px;font-size:14px}.top3 button:first-child{grid-column:1/-1;font-size:17px}[dir=ltr] #lang{float:right!important}.olist{max-height:340px;overflow:auto;margin-top:8px}.olist button{display:flex;justify-content:space-between;gap:8px;text-align:start;margin:6px 0 0;padding:11px 12px;background:#f3f8fd;color:#14324f;font-weight:700}.olist small{color:#6b8299;font-weight:400}.olist .cur{background:#ffc233}.ok{color:#1a8a3a;font-weight:800;text-align:center;margin-top:8px}.err{color:#c62828}.empty{color:#6b8299;font-size:14px}</style></head><body>"
            + "<header><button id='lang' type='button' style='float:left;width:auto;margin:0;padding:8px 14px;background:#fff;color:#0a3f7d'>English</button><b id='hName'>ملف المريض</b><small>Medica Mall Scope • متصل بالجهاز<span id='ver'></span></small></header><main>"
            + "<div class='card top3'><button data-c='n:live' style='background:#0a3f7d'>🖥 شاشة العرض الكاملة</button><button id='goPt' type='button' class='ghost'>🧾 بيانات المريض</button><button id='goRep' type='button' class='ghost'>📄 التقرير</button><button id='goOld' type='button' class='ghost' style='grid-column:1/-1'>🗂 ملفات المرضى المحفوظة</button></div>"
            + "<div class='card'><h2>🎛 التحكم في صورة المنظار</h2>"
            + "<div class='big2'><button data-c='btnSnap'>📷 صورة</button><button class='red' data-c='btnRec' id='cRec'>⏺ تسجيل فيديو</button></div>"
            + "<div class='ctl' style='margin-top:8px'><button class='ghost' data-c='n:screen' id='cScr'>🗂 شاشة المرضى</button><button class='ghost' data-c='n:reconnect'>🔌 إعادة توصيل</button><button class='ghost' data-c='n:wifi'>📡 بث Wi-Fi</button></div>"
            + "<p class='empty' id='cWeb'>الإضاءة والتباين والتكبير والتجميد بيشتغلوا على شاشة الكشف (شاشة المرضى).</p>"
            + "<div class='ctl' style='margin-top:8px'><button class='ghost' data-c='btnFreeze' id='cFreeze'>تجميد</button><button class='ghost' data-c='btnRotate'>تدوير ⟳</button><button class='ghost' data-c='btnFlip'>ميرور ⇋</button>"
            + "<button class='ghost' data-c='btnFlipV'>قلب ⇅</button><button class='ghost' data-c='btnWB'>⚪ وايت بالانس</button><button class='ghost' data-c='btnStab'>🎯 تثبيت الصورة</button><button class='ghost' data-c='btnViewReset'>↺ افتراضي</button>"
            + "<button class='ghost' data-c='btnMic' id='cMic'>🎤 الصوت</button><button class='ghost' data-c='dev:photo' id='cDevP'>زرار الجهاز: صورة</button><button class='ghost' data-c='dev:video' id='cDevV'>زرار الجهاز: فيديو</button></div>"
            + "<div class='sl'><button class='ghost' data-s='sBright' data-d='-5'>−</button><div>الإضاءة<b id='v_sBright'>100</b></div><button class='ghost' data-s='sBright' data-d='5'>+</button></div>"
            + "<div class='sl'><button class='ghost' data-s='sContrast' data-d='-5'>−</button><div>التباين<b id='v_sContrast'>100</b></div><button class='ghost' data-s='sContrast' data-d='5'>+</button></div>"
            + "<div class='sl'><button class='ghost' data-s='sSat' data-d='-5'>−</button><div>تشبّع الألوان<b id='v_sSat'>100</b></div><button class='ghost' data-s='sSat' data-d='5'>+</button></div>"
            + "<div class='sl'><button class='ghost' data-s='sZoom' data-d='-5'>−</button><div>التكبير<b id='v_sZoom'>100</b></div><button class='ghost' data-s='sZoom' data-d='5'>+</button></div>"
            + "<p class='empty' id='cMsg'></p></div>"
            + "<div class='card' id='oldCard'><h2>🗂 ملفات المرضى المحفوظة</h2><input id='oq' placeholder='بحث بالاسم أو الموبايل'><div id='olist' class='olist'></div></div>"
            + "<div class='card' id='newCard'><h2>➕ تسجيل مريض جديد</h2><label>اسم المريض</label><input id='nName'>"
            + "<div class='row'><div><label>السن</label><input id='nAge' type='number' min='0' max='120' inputmode='numeric'></div>"
            + "<div><label>النوع</label><select id='nSex'><option value=''>—</option><option>ذكر</option><option>أنثى</option></select></div></div>"
            + "<label>رقم الموبايل</label><input id='nPhone' dir='ltr' inputmode='tel'>"
            + "<button id='nGo' type='button'>بدء جلسة المريض على الجهاز</button><p class='empty' id='nMsg'></p></div>"
            + "<div id='pt'><div class='card'><h2>📷 الصور والفيديوهات</h2><div class='gal' id='gal'></div>"
            + "<p class='empty' id='galHint'>اضغط على أي ملف علشان تفتحه أو تحفظه على الموبايل، وبعدين ابعته من الموبايل.</p>"
            + "<button id='rep' type='button' style='background:#0a3f7d'>📄 تقرير المريض (PDF على الموبايل)</button>"
            + "<a class='btn wa' id='wa' target='_blank' rel='noopener'>واتساب للمريض (محتاج نت)</a></div>"
            + "<div class='card'><h2>🧾 بيانات المريض</h2>"
            + "<label>اسم المريض</label><input id='name'>"
            + "<div class='row'><div><label>السن</label><input id='age' type='number' min='0' max='120' inputmode='numeric'></div>"
            + "<div><label>النوع</label><select id='sex'><option value=''>—</option><option>ذكر</option><option>أنثى</option></select></div></div>"
            + "<label>رقم الموبايل</label><input id='phone' dir='ltr' inputmode='tel'>"
            + "<label>التشخيص / الملاحظات</label><textarea id='notes' placeholder='اكتب التشخيص هنا…'></textarea></div>"
            + "<div class='card'><h2>✍️ إمضاء الدكتور</h2><label>اسم الدكتور</label><input id='doctor'>"
            + "<label>الإمضاء (بالصباع)</label><canvas id='pad'></canvas><button class='ghost' id='clr' type='button'>مسح الإمضاء</button></div>"
            + "<button id='save' type='button'>حفظ في ملف المريض على الجهاز</button></div><p class='empty' id='noPt' style='display:none;text-align:center'>مفيش مريض مفتوح على الجهاز دلوقتي. افتح جلسة مريض على البوكس واعمل QR جديد علشان تشوف ملفه.</p><div id='msg'></div><p style='text-align:center'><a href='diag' id='diagL' style='color:#6b8299;font-size:13px'>🛠 معلومات للدعم</a></p></main><script>"
            + "var base=location.pathname.replace(/\\/$/,''),D={},dirty=false,signed=false;"
            + "var $=function(i){return document.getElementById(i)};"
            + "var pad=$('pad'),g=pad.getContext('2d');"
            + "function fit(){var r=pad.getBoundingClientRect(),k=window.devicePixelRatio||1;pad.width=r.width*k;pad.height=r.height*k;g.setTransform(k,0,0,k,0,0);g.lineWidth=3;g.lineCap='round';g.strokeStyle='#0a2a5c';"
            + "if(D.sign&&!dirty){var i=new Image();i.onload=function(){var s=Math.min(r.width/i.width,r.height/i.height);g.drawImage(i,(r.width-i.width*s)/2,(r.height-i.height*s)/2,i.width*s,i.height*s)};i.src=D.sign}}"
            + "var drawing=false;function pos(e){var r=pad.getBoundingClientRect();return[e.clientX-r.left,e.clientY-r.top]}"
            + "pad.addEventListener('pointerdown',function(e){if(!dirty){g.clearRect(0,0,pad.width,pad.height)}drawing=true;dirty=true;signed=true;pad.setPointerCapture(e.pointerId);var p=pos(e);g.beginPath();g.moveTo(p[0],p[1])});"
            + "pad.addEventListener('pointermove',function(e){if(!drawing)return;var p=pos(e);g.lineTo(p[0],p[1]);g.stroke()});"
            + "pad.addEventListener('pointerup',function(){drawing=false});"
            + "$('clr').onclick=function(){g.clearRect(0,0,pad.width,pad.height);dirty=true;signed=false};"
            + "function wa(){var d=String($('phone').value||'').replace(/\\D/g,'');if(d.indexOf('00')===0)d=d.slice(2);if(d.indexOf('0')===0)d='20'+d.slice(1);"
            + "$('wa').href=(d?'https://wa.me/'+d:'https://wa.me/')+'?text='+encodeURIComponent('صور الفحص – '+($('name').value||''))}"
            + "function st(s){if(!s)return;['sBright','sContrast','sSat','sZoom'].forEach(function(k){if(s[k]!=null)$('v_'+k).textContent=s[k]});"
            + "if(s.rec!=null){$('cRec').textContent=T(s.rec?'⏹ إيقاف التسجيل':'⏺ تسجيل فيديو');$('cRec').firstChild.__ar=null}if(s.freeze!=null)$('cFreeze').classList.toggle('on',!!s.freeze);if(s.mirror!=null)document.querySelector(\"[data-c='btnFlip']\").classList.toggle('on',!!s.mirror);if(s.flipv!=null)document.querySelector(\"[data-c='btnFlipV']\").classList.toggle('on',!!s.flipv);if(s.wb!=null)document.querySelector(\"[data-c='btnWB']\").classList.toggle('on',!!s.wb);if(s.stab!=null)document.querySelector(\"[data-c='btnStab']\").classList.toggle('on',!!s.stab);if(s.mic!=null)$('cMic').classList.toggle('on',!/مقفول/.test(s.mic));if(s.v)$('ver').textContent=' • v'+s.v;"
            + "if(s.mic!=null){$('cMic').textContent=LANG==='en'?(/مقفول/.test(s.mic)?'🎤 Sound: off':'🎤 Sound: on'):s.mic;$('cMic').firstChild.__ar=null}if(s.dev){$('cDevP').classList.toggle('on',s.dev==='photo');$('cDevV').classList.toggle('on',s.dev==='video')}"
            + "if(s.box){$('cWeb').style.display=s.box==='live'?'':'none'}"
            + "if(s.n!=null&&D.pid&&s.n!==(D.files||[]).length)setTimeout(load,1500)}"
            + "function cmd(o){$('cMsg').textContent='';return fetch(base+'/cmd',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(o)}).then(function(r){if(!r.ok)throw 0;return r.json()}).then(st)"
            + ".catch(function(){$('cMsg').innerHTML=\"<span class='err'>الجهاز مش بيرد. اتأكد إن الموبايل على نفس الواي فاي، أو اعمل QR جديد.</span>\"})}"
            + "document.querySelectorAll('[data-c]').forEach(function(b){b.onclick=function(){cmd({a:'click',id:b.getAttribute('data-c')})}});"
            + "document.querySelectorAll('[data-s]').forEach(function(b){b.onclick=function(){cmd({a:'step',id:b.getAttribute('data-s'),d:+b.getAttribute('data-d')})}});"
            + "setInterval(function(){if(!document.hidden)cmd({a:'state'})},4000);"
            + "$('nGo').onclick=function(){var n=$('nName').value.trim();if(!n){$('nName').focus();return}"
            + "cmd({a:'newpt',name:n,age:$('nAge').value,sex:$('nSex').value,phone:$('nPhone').value.trim()}).then(function(){"
            + "['nName','nAge','nPhone'].forEach(function(k){$(k).value=''});$('nSex').value='';$('nMsg').textContent='✔ الجلسة اتفتحت على الجهاز لـ '+n;D={};setTimeout(load,1500)})};"
            + "var EN={\"ملف المريض\": \"Patient file\", \"Medica Mall Scope • متصل بالجهاز\": \"Medica Mall Scope • connected to the box\", \"English\": \"عربي\", \"🖥 شاشة العرض الكاملة\": \"🖥 Full-screen view\", \"🧾 بيانات المريض\": \"🧾 Patient data\", \"🗂 ملفات المرضى المحفوظة\": \"🗂 Saved patient files\", \"رجوع\": \"Back\", \"بحث بالاسم أو الموبايل\": \"Search by name or mobile\", \"جاري التحميل…\": \"Loading…\", \"مفيش مرضى\": \"No patients\", \"مسح\": \"Delete\", \"مسح ملف المريض\": \"Delete the patient file\", \"بالكامل (البيانات والصور والفيديوهات)؟ مش هينفع يرجع.\": \"completely (data, photos and videos)? This cannot be undone.\", \"جاري فتح الملف…\": \"Opening the file…\", \"📄 التقرير\": \"📄 Report\", \"🎛 التحكم في صورة المنظار\": \"🎛 Scope picture controls\", \"📷 صورة\": \"📷 Photo\", \"⏺ تسجيل فيديو\": \"⏺ Record video\", \"⏹ إيقاف التسجيل\": \"⏹ Stop recording\", \"🗂 شاشة المرضى\": \"🗂 Patients screen\", \"🔌 إعادة توصيل\": \"🔌 Reconnect\", \"📡 بث Wi-Fi\": \"📡 Wi-Fi stream\", \"الإضاءة والتباين والتكبير والتجميد بيشتغلوا على شاشة الكشف (شاشة المرضى).\": \"Brightness, contrast, zoom and freeze work on the exam screen (Patients screen).\", \"تجميد\": \"Freeze\", \"تدوير ⟳\": \"Rotate ⟳\", \"ميرور ⇋\": \"Mirror ⇋\", \"قلب ⇅\": \"Flip ⇅\", \"⚪ وايت بالانس\": \"⚪ White balance\", \"🎯 تثبيت الصورة\": \"🎯 Stabilize\", \"↺ افتراضي\": \"↺ Default\", \"🎤 الصوت\": \"🎤 Sound\", \"زرار الجهاز: صورة\": \"Scope button: photo\", \"زرار الجهاز: فيديو\": \"Scope button: video\", \"الإضاءة\": \"Brightness\", \"التباين\": \"Contrast\", \"تشبّع الألوان\": \"Saturation\", \"التكبير\": \"Zoom\", \"➕ تسجيل مريض جديد\": \"➕ New patient\", \"اسم المريض\": \"Patient name\", \"السن\": \"Age\", \"النوع\": \"Sex\", \"ذكر\": \"Male\", \"أنثى\": \"Female\", \"رقم الموبايل\": \"Mobile number\", \"بدء جلسة المريض على الجهاز\": \"Start the patient's session on the box\", \"📷 الصور والفيديوهات\": \"📷 Photos and videos\", \"اضغط على أي ملف علشان تفتحه أو تحفظه على الموبايل، وبعدين ابعته من الموبايل.\": \"Tap a file to open or save it on the phone, then send it from the phone.\", \"لسه مفيش صور للمريض ده.\": \"No photos for this patient yet.\", \"📄 تقرير المريض (PDF على الموبايل)\": \"📄 Patient report (PDF on the phone)\", \"واتساب للمريض (محتاج نت)\": \"WhatsApp the patient (needs internet)\", \"التشخيص / الملاحظات\": \"Diagnosis / notes\", \"اكتب التشخيص هنا…\": \"Write the diagnosis here…\", \"✍️ إمضاء الدكتور\": \"✍️ Doctor's signature\", \"اسم الدكتور\": \"Doctor's name\", \"الإمضاء (بالصباع)\": \"Signature (with your finger)\", \"مسح الإمضاء\": \"Clear signature\", \"حفظ في ملف المريض على الجهاز\": \"Save to the patient's file on the box\", \"جاري الحفظ…\": \"Saving…\", \"مفيش مريض مفتوح على الجهاز دلوقتي. افتح جلسة مريض على البوكس واعمل QR جديد علشان تشوف ملفه.\": \"No patient is open on the box. Register a new patient above.\", \"التحكم في المنظار\": \"Scope control\", \"▶ فيديو\": \"▶ Video\", \"تقرير فحص بالمنظار • Medica Mall\": \"Endoscopy report • Medica Mall\", \"الاسم\": \"Name\", \"الموبايل\": \"Mobile\", \"الصور\": \"Photos\", \"الفيديوهات\": \"Videos\", \"الطبيب\": \"Doctor\", \"حفظ PDF / طباعة\": \"Save PDF / Print\", \"من قايمة الطباعة اختار «حفظ كـ PDF».\": \"In the print menu choose “Save as PDF”.\", \"✔ اتحفظ في ملف المريض على الجهاز\": \"✔ Saved to the patient's file on the box\", \"مقدرتش أحفظ. اتأكد إن الموبايل على نفس الواي فاي، أو اعمل QR جديد.\": \"Couldn't save. Check the phone is on the box's Wi-Fi, or make a new QR.\", \"الجهاز مش بيرد. اتأكد إن الموبايل على نفس الواي فاي، أو اعمل QR جديد.\": \"The box isn't answering. Check the phone is on the box's Wi-Fi, or make a new QR.\", \"الرابط انتهى. اعمل QR جديد من الجهاز.\": \"The link has expired. Make a new QR on the box.\"},LANG=localStorage.getItem('mmLang')||'ar';"
            + "function T(t){return LANG==='en'&&EN[t]?EN[t]:t}"
            + "function tr(root){var w=document.createTreeWalker(root,NodeFilter.SHOW_TEXT),n;while(n=w.nextNode()){if(n.parentNode&&/SCRIPT|STYLE/.test(n.parentNode.nodeName))continue;"
            + "if(n.__ar==null)n.__ar=n.nodeValue.trim();if(!n.__ar)continue;var e=LANG==='en'?EN[n.__ar]:null;var v=e||n.__ar;if(n.nodeValue.trim()!==v)n.nodeValue=v}"
            + "root.querySelectorAll&&root.querySelectorAll('[placeholder]').forEach(function(x){if(x.__ph==null)x.__ph=x.getAttribute('placeholder');x.setAttribute('placeholder',LANG==='en'&&EN[x.__ph]?EN[x.__ph]:x.__ph)})}"
            + "function setLang(l){LANG=l;localStorage.setItem('mmLang',l);document.documentElement.dir=l==='en'?'ltr':'rtl';document.documentElement.lang=l;tr(document.body)}"
            + "$('diagL').href=base+'/diag';$('lang').onclick=function(){setLang(LANG==='en'?'ar':'en')};"
            + "$('goPt').onclick=function(){(D.pid?$('pt'):$('newCard')).scrollIntoView({behavior:'smooth'})};"
            + "$('goRep').onclick=function(){if(!D.pid){$('newCard').scrollIntoView({behavior:'smooth'});return}$('rep').click()};"
            + "var OL=null;function olist(){var q=($('oq').value||'').trim(),b=$('olist');if(!OL){b.innerHTML=\"<p class='empty'>\"+T('جاري التحميل…')+\"</p>\";return}"
            + "var L=OL.filter(function(p){return !q||(p.name||'').indexOf(q)>=0||(p.phone||'').indexOf(q)>=0});b.innerHTML='';if(!L.length){b.innerHTML=\"<p class='empty'>\"+T('مفيش مرضى')+\"</p>\";return}"
            + "L.forEach(function(p){var x=document.createElement('button');x.type='button';if(p.id===D.pid)x.className='cur';var n=document.createElement('span');n.textContent=p.name||'—';"
            + "var m=document.createElement('small');m.textContent=(p.age?p.age+' • ':'')+(p.at?new Date(p.at).toLocaleDateString(LANG==='en'?'en-GB':'ar-EG'):'');x.appendChild(n);x.appendChild(m);"
            + "var dl=document.createElement('span');dl.textContent='🗑';dl.title=T('مسح');dl.style.cssText='float:left;padding:2px 10px;font-size:18px;color:#c0392b';x.insertBefore(dl,x.firstChild);"
            + "dl.onclick=function(ev){ev.stopPropagation();if(!confirm(T('مسح ملف المريض')+' «'+(p.name||'—')+'» '+T('بالكامل (البيانات والصور والفيديوهات)؟ مش هينفع يرجع.')))return;"
            + "cmd({a:'delpt',id:p.id});OL=OL.filter(function(z){return z.id!==p.id});if(p.id===D.pid){D={};$('pt').style.display='none'}olist();setTimeout(getList,1200)};"
            + "x.onclick=function(){cmd({a:'openpt',id:p.id});$('olist').innerHTML=\"<p class='empty'>\"+T('جاري فتح الملف…')+\"</p>\";D={};setTimeout(function(){load();setTimeout(function(){$('pt').scrollIntoView({behavior:'smooth'});getList()},600)},1200)};b.appendChild(x)})}"
            + "function getList(){fetch(base+'/cmd',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({a:'list'})}).then(function(r){return r.json()}).then(function(s){if(s.list){OL=s.list;olist()}else setTimeout(getList,700)}).catch(function(){})}"
            + "$('oq').oninput=olist;$('goOld').onclick=function(){$('oldCard').scrollIntoView({behavior:'smooth'})};getList();setTimeout(getList,1500);"
            + "function esc(t){return String(t==null?'':t).replace(/[&<>\"]/g,function(c){return{'&':'&amp;','<':'&lt;','>':'&gt;','\"':'&quot;'}[c]})}"
            + "$('rep').onclick=function(){"
            + "var ph=(D.files||[]).filter(function(f){return f.type==='photo'});var vd=(D.files||[]).filter(function(f){return f.type!=='photo'});var dt=new Date().toLocaleDateString('ar-EG');"
            + "var h=\"<!doctype html><html lang='ar' dir='rtl'><head><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'><title>تقرير \"+esc($('name').value)+\"</title>"
            + "<style>body{font:15px/1.6 system-ui,Tahoma,sans-serif;color:#14324f;margin:18px}h1{font-size:20px;color:#0a3f7d;margin:0 0 4px}table{border-collapse:collapse;width:100%;margin:10px 0}td{border:1px solid #cddcec;padding:6px 8px}"
            + ".g{display:grid;grid-template-columns:repeat(3,1fr);gap:6px}.g img{width:100%;border-radius:6px}.sg img{max-height:90px}.np{text-align:center;margin:14px 0}.np button{font:inherit;font-weight:800;padding:12px 22px;border:0;border-radius:10px;background:#116eb5;color:#fff}@media print{.np{display:none}}</style></head><body>"
            + "<h1>تقرير فحص بالمنظار • Medica Mall</h1><div>\"+dt+\"</div>"
            + "<table><tr><td>الاسم</td><td>\"+esc($('name').value)+\"</td><td>السن</td><td>\"+esc($('age').value)+\"</td></tr><tr><td>النوع</td><td>\"+esc($('sex').value)+\"</td><td>الموبايل</td><td>\"+esc($('phone').value)+\"</td></tr></table>"
            + "<h3>التشخيص / الملاحظات</h3><div style='white-space:pre-wrap'>\"+esc($('notes').value||'—')+\"</div>"
            + "<h3>الصور</h3><div class='g'>\"+ph.map(function(f){return \"<img src='\"+location.origin+base+'/f/'+f.id+'/'+encodeURIComponent(f.name)+\"'>\"}).join('')+\"</div>"
            + "\"+(vd.length?\"<h3>الفيديوهات</h3><div class='g'>\"+vd.map(function(f){var u=location.origin+base+'/f/'+f.id+'/'+encodeURIComponent(f.name);return \"<div><video controls playsinline preload='metadata' style='width:100%;border-radius:6px;background:#000' src='\"+u+\"#t=0.5'></video><small>\"+esc(f.name)+\"</small></div>\"}).join('')+\"</div>\":'')+\""
            + "<h3>الطبيب</h3><div>\"+esc($('doctor').value)+\"</div><div class='sg'>\"+(signed||(!dirty&&D.sign)?\"<img src='\"+(dirty?pad.toDataURL('image/png'):D.sign)+\"'>\":'')+\"</div>"
            + "<div class='np'><button onclick='window.print()'>حفظ PDF / طباعة</button><p>من قايمة الطباعة اختار «حفظ كـ PDF».</p></div></body></html>\";"
            + "var css=h.slice(h.indexOf('<style>')+7,h.indexOf('</style>')).replace(/(^|\\})\\s*([^{}@]+)\\{/g,function(m,a,sel){return a+sel.split(',').map(function(x){x=x.trim();return x==='body'?'#repView':'#repView '+x}).join(',')+'{'});"
            + "var body=h.slice(h.indexOf('<body>')+6,h.indexOf('</body>'));var v=$('repView');if(!v){v=document.createElement('div');v.id='repView';document.body.appendChild(v)}"
            + "v.innerHTML='<style>'+css+'#repView{position:fixed!important;inset:0!important;margin:0!important;z-index:99;background:#fff!important;overflow:auto;padding:18px}@media print{body>*:not(#repView){display:none!important}#repView{position:static;overflow:visible}}</style>'"
            + "+\"<button type='button' class='np' id='repX' style='background:#e6f0fa;color:#0a3f7d;margin:0 0 10px'>\"+T('رجوع')+\"</button>\"+body;"
            + "v.style.display='block';$('repX').onclick=function(){v.style.display='none'};if(LANG==='en'){tr(v)};window.scrollTo(0,0)};"
            + "function load(){fetch(base+'/data.json',{cache:'no-store'}).then(function(r){if(!r.ok)throw 0;return r.json()}).then(function(d){var first=!D.pid&&!D._l;D=d;D._l=1;"
            + "if(!d.pid){$('pt').style.display='none';$('noPt').style.display='block';$('hName').textContent='التحكم في المنظار';return}$('pt').style.display='';$('noPt').style.display='none';"
            + "if(first){"
            + "['name','age','sex','phone','notes','doctor'].forEach(function(k){$(k).value=d[k]||''});fit()}$('hName').textContent=d.name||'ملف المريض';"
            + "var gal=$('gal');gal.innerHTML='';(d.files||[]).forEach(function(f){var a=document.createElement('a');a.href=base+'/f/'+f.id+'/'+encodeURIComponent(f.name);a.target='_blank';a.setAttribute('download',f.name);"
            + "if(f.type==='photo'){var im=document.createElement('img');im.loading='lazy';im.src=a.href;a.appendChild(im)}else{var v=document.createElement('video');v.preload='metadata';v.muted=true;v.src=a.href+'#t=0.1';a.appendChild(v);var t=document.createElement('span');t.textContent='▶ فيديو';a.appendChild(t)}gal.appendChild(a)});"
            + "$('galHint').textContent=(d.files||[]).length?'اضغط على أي ملف علشان تفتحه أو تحفظه على الموبايل، وبعدين ابعته من الموبايل.':'لسه مفيش صور للمريض ده.';wa();if(LANG==='en')tr(document.body)}).catch(function(){$('msg').innerHTML=\"<p class='err'>الرابط انتهى. اعمل QR جديد من الجهاز.</p>\";tr($('msg'))})}if(LANG==='en')setLang('en');load();cmd({a:'state'});"
            + "$('phone').oninput=wa;$('name').oninput=wa;window.addEventListener('resize',function(){if(!dirty)fit()});"
            + "$('save').onclick=function(){var b=$('save');b.disabled=true;b.textContent='جاري الحفظ…';"
            + "var o={name:$('name').value.trim(),age:$('age').value,sex:$('sex').value,phone:$('phone').value.trim(),notes:$('notes').value,doctor:$('doctor').value.trim()};"
            + "if(dirty)o.sign=signed?pad.toDataURL('image/png'):'';"
            + "fetch(base+'/save',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(o)}).then(function(r){if(!r.ok)throw 0;"
            + "$('msg').innerHTML=\"<p class='ok'>✔ اتحفظ في ملف المريض على الجهاز</p>\"}).catch(function(){$('msg').innerHTML=\"<p class='err'>مقدرتش أحفظ. اتأكد إن الموبايل على نفس الواي فاي، أو اعمل QR جديد.</p>\"})"
            + ".then(function(){b.disabled=false;b.textContent='حفظ في ملف المريض على الجهاز'})};"
            + "</script></body></html>";
}
