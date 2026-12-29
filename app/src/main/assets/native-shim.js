/* mmErrLog: page errors go to the app log (support page) */
window.addEventListener('error',function(e){try{console.error('[page error] '+e.message+' @'+(e.filename||'')+':'+(e.lineno||''))}catch(x){}});
window.addEventListener('unhandledrejection',function(e){try{console.error('[page promise] '+(e.reason&&e.reason.message||e.reason))}catch(x){}});
/* Medica Mall Scope – Android bridge.
   Makes the USB scope (read natively via UVC) look like a normal camera to the web app,
   and routes downloads / share / report printing / external links to Android. */
(function () {
  var N = window.BesNative;
  if (!N) return;
  var FAKE = 'besdata-usb-native', LABEL = 'BESDATA Endoscope (USB)';
  var md = navigator.mediaDevices;
  var sleep = function (ms) { return new Promise(function (r) { setTimeout(r, ms); }); };
  var connected = function () { try { return N.isConnected(); } catch (e) { return false; } };

  /* ---------------- camera ---------------- */
  var active = null;
  var tvWebVisible = false;
  window.__mmTvSetVisible = function (v) { tvWebVisible = !!v; };
  if (md && md.getUserMedia) {
    var _gum = md.getUserMedia.bind(md);
    var _enum = md.enumerateDevices.bind(md);

    var wantsNative = function (c) {
      if (!c || !c.video || !connected()) return false;
      var v = c.video;
      if (v === true || !v.deviceId) return true;
      var id = v.deviceId;
      var s = typeof id === 'string' ? id : (id.exact || id.ideal);
      if (Array.isArray(s)) return s.indexOf(FAKE) >= 0;
      return s === FAKE;
    };

    var nativeStream = async function () {
      if (active) active.stop();
      var sz = String(N.frameSize() || '1280x720').split('x').map(Number);
      var c = document.createElement('canvas');
      c.width = sz[0] || 1280; c.height = sz[1] || 720;
      var ctx = c.getContext('2d');
      ctx.fillStyle = '#000'; ctx.fillRect(0, 0, c.width, c.height);
      var stream = c.captureStream(30);
      var t = stream.getVideoTracks()[0];
      var st = { running: true, ended: false };
      var gs = t.getSettings ? t.getSettings.bind(t) : function () { return {}; };
      try { Object.defineProperty(t, 'label', { get: function () { return LABEL; } }); } catch (e) {}
      try { Object.defineProperty(t, 'readyState', { get: function () { return st.ended ? 'ended' : 'live'; } }); } catch (e) {}
      t.getSettings = function () { return Object.assign({}, gs(), { deviceId: FAKE, width: c.width, height: c.height, frameRate: 30 }); };
      t.getCapabilities = function () { return {}; };
      var _stop = t.stop.bind(t);
      t.stop = function () { st.running = false; st.ended = true; _stop(); if (active && active.track === t) active = null; };

      var first = null, gotFirst = new Promise(function (r) { first = r; });
      // pipelined: the next frame is already being encoded/fetched while this one is decoded and drawn
      var getFrame = function () {
        return fetch('/uvc/frame.jpg?t=' + Date.now(), { cache: 'no-store' })
          .then(function (r) { return r.status === 200 ? r.blob() : null; })
          .catch(function () { return undefined; });
      };
      (async function loop() {
        var next = null;
        while (st.running) {
          if (!tvWebVisible) { next = null; await sleep(120); continue; }
          if (!next) next = getFrame();
          var blob = await next;
          next = st.running ? getFrame() : null;
          if (blob === undefined) { await sleep(200); continue; }
          if (!blob) { await sleep(30); continue; }
          try {
            var bmp = await createImageBitmap(blob);
            if (c.width !== bmp.width || c.height !== bmp.height) { c.width = bmp.width; c.height = bmp.height; }
            ctx.drawImage(bmp, 0, 0);
            if (bmp.close) bmp.close();
            first();
          } catch (e) { await sleep(60); }
        }
      })();
      active = {
        track: t,
        stop: function () { st.running = false; },
        end: function () {
          if (st.ended) return;
          st.running = false; st.ended = true;
          try { t.dispatchEvent(new Event('ended')); } catch (e) {}
        }
      };
      await Promise.race([gotFirst, sleep(2000)]);
      return stream;
    };

    md.getUserMedia = function (c) { return wantsNative(c) ? nativeStream() : _gum(c); };
    md.enumerateDevices = async function () {
      var l = [];
      // when the scope is on USB, skip the WebView's own camera scan: on the box it runs every 2.5 s and only costs CPU
      if (!connected()) { try { l = await _enum(); } catch (e) {} }
      if (connected()) {
        l = [{ deviceId: FAKE, groupId: 'besdata', kind: 'videoinput', label: LABEL, toJSON: function () { return this; } }].concat(Array.from(l));
      }
      return l;
    };
  }

  /* scope's own button: 1 press = photo, 2 presses = record */
  var btnT = null;
  var clickId = function (id) { var b = document.getElementById(id); if (b && !b.disabled) b.click(); };
  var onButton = function () {
    if (btnT) { clearTimeout(btnT); btnT = null; clickId('btnRec'); return; }
    btnT = setTimeout(function () { btnT = null; clickId('btnSnap'); }, 400);
  };

  /* new exam-screen version downloaded in the background */
  var showUpdateBar = function () {
    if (document.getElementById('mmUpd')) return;
    var d = document.createElement('div');
    d.id = 'mmUpd';
    d.style.cssText = 'position:fixed;left:10px;right:10px;top:10px;z-index:99999;background:#0a3f7d;color:#fff;border-radius:14px;padding:10px 12px;display:flex;align-items:center;gap:10px;font:14px/1.5 system-ui,sans-serif;box-shadow:0 8px 24px rgba(10,63,125,.35);direction:rtl';
    d.innerHTML = '<div style="flex:1"><b>✨ فيه تحديث لشاشة الكشف</b><br><span style="color:#cfe6fb;font-size:12.5px">المرضى والصور مش هتتأثر</span></div>'
      + '<button id="mmUpdGo" style="background:#ffc233;color:#0a3f7d;border:0;border-radius:999px;padding:8px 14px;font-weight:800">تحديث دلوقتي</button>'
      + '<button id="mmUpdX" style="background:transparent;border:0;color:#cfe6fb;font-size:20px">×</button>';
    document.body.appendChild(d);
    document.getElementById('mmUpdGo').onclick = function () { N.reloadWeb(); };
    document.getElementById('mmUpdX').onclick = function () { d.remove(); };
  };

  /* events from Android */
  window.__besNative = function (evt) {
    if (evt === 'button') { onButton(); return; }
    if (evt === 'webupdate') { showUpdateBar(); return; }
    if ((evt === 'detached' || evt === 'closed') && active) active.end();
    if (evt === 'open') N.toast('المنظار اتوصل ✔');
    try { md && md.dispatchEvent(new Event('devicechange')); } catch (e) {}
  };


  /* Native Android capture -> patient-session bridge */
  window.__mmImportNativeMedia = function (item) {
    if (!item || !item.url) return;
    if (typeof window.__mmPageImportNativeMedia === 'function') {
      window.__mmPageImportNativeMedia(item);
      return;
    }
    (window.__mmPendingNativeMedia = window.__mmPendingNativeMedia || []).push(item);
  };

  /* ---------------- Android TV / D-pad adaptation ---------------- */
  var installTvMode = function () {
    if (!document.body || document.documentElement.getAttribute('data-mm-tv') === '1') return;
    document.documentElement.setAttribute('data-mm-tv', '1');

    var css = document.createElement('style');
    css.id = 'mmTvCss';
    css.textContent =
      ':focus{outline:4px solid #ffc233!important;outline-offset:3px!important;box-shadow:0 0 0 3px rgba(17,110,181,.35)!important}' +
      'button,a[href],select,input,textarea,[role="button"],[onclick]{scroll-margin:90px}' +
      '@media (min-width:900px){' +
      'html,body{width:100%!important;min-height:100%!important;overflow:auto!important;background:#eef5fc!important}' +
      'header{position:sticky!important;top:0!important;z-index:20!important;padding:6px 12px!important;gap:8px!important;min-height:58px!important}' +
      '.brand{gap:8px!important}.logo{width:40px!important;height:40px!important}.bes{height:20px!important}.brand h1{font-size:16px!important}.brand small{font-size:10px!important}' +
      '.chips{gap:5px!important;align-items:center!important}.chip{padding:4px 8px!important;font-size:11px!important;min-height:32px!important}' +
      '#btnPatients,#btnSettings{min-width:120px!important;min-height:42px!important;font-size:13px!important;padding:7px 12px!important}' +
      'main{grid-template-columns:minmax(0,1.35fr) minmax(315px,.65fr)!important;gap:10px!important;padding:10px!important;align-items:start!important}' +
      '.card{padding:10px!important;border-radius:12px!important;box-shadow:0 2px 9px rgba(10,63,125,.08)!important}' +
      '.stage{aspect-ratio:1/1!important;max-height:calc(100vh - 290px)!important;width:min(100%,calc(100vh - 290px))!important;min-height:300px!important;border-radius:12px!important}' +
      '.ov{font-size:12px!important}.toolbar{display:grid!important;grid-template-columns:repeat(5,minmax(0,1fr))!important;gap:6px!important;margin-top:8px!important}' +
      '.toolbar .sep{display:none!important}.toolbar button,.toolbar select{width:100%!important;min-width:0!important;max-width:none!important;padding:7px 7px!important;font-size:12px!important;min-height:42px!important;justify-content:center!important;text-align:center!important}' +
      '#btnSnap,#btnRec{font-size:14px!important;font-weight:800!important}#btnRescan,#camQuick{display:none!important}' +
      '.sliders{grid-template-columns:repeat(4,minmax(0,1fr))!important;gap:6px!important;margin-top:8px!important}' +
      '.sliders>div{text-align:center!important;position:relative!important;padding:7px 4px!important;border:1px solid #dce9f5!important;border-radius:10px!important;background:#f8fbff!important}.sliders label{font-size:11px!important;margin:0 0 2px!important;line-height:1.25!important}' +
      'aside{gap:10px!important}.side h2{font-size:14px!important;margin-bottom:6px!important;gap:6px!important}.side h2 span{gap:5px!important}.side h2 button{min-height:36px!important;padding:6px 9px!important;font-size:11px!important}' +
      '.patient{padding:8px 10px!important}.patient b{font-size:15px!important}.patient div{font-size:11px!important}' +
      '.gallery{grid-template-columns:repeat(2,minmax(0,1fr))!important;gap:7px!important;max-height:310px!important}.item{border-radius:9px!important}.item:focus{border-color:#ffc233!important;outline:3px solid #ffc233!important}' +
      '.actions{display:grid!important;grid-template-columns:repeat(2,minmax(0,1fr))!important;gap:6px!important}.actions button,.actions .upl{width:100%!important;min-height:40px!important;padding:7px 7px!important;font-size:11px!important;justify-content:center!important}' +
      '.hint{display:none!important}footer{display:none!important}' +
      'dialog{width:min(720px,92vw)!important;max-height:88vh!important;border-radius:14px!important}.dlg-h{padding:10px 14px!important}.dlg-h h3{font-size:16px!important}.dlg-h button{width:44px!important;height:40px!important;justify-content:center!important}' +
      '.dlg-b{padding:10px 14px!important;max-height:66vh!important;overflow:auto!important}.dlg-b label{font-size:12px!important;margin:6px 0 3px!important}.dlg-b input,.dlg-b select,.dlg-b textarea{min-height:44px!important;font-size:13px!important;padding:8px 10px!important}.dlg-b textarea{min-height:88px!important}' +
      '.dlg-f{padding:9px 14px!important;display:grid!important;grid-template-columns:repeat(2,minmax(0,1fr))!important;gap:8px!important}.dlg-f .sep{display:none!important}.dlg-f button{width:100%!important;min-height:42px!important;justify-content:center!important}' +
      '.grid2{gap:0 10px!important}.plist{gap:7px!important}.prow{padding:7px 9px!important;border-radius:10px!important;gap:8px!important}.prow b{font-size:13px!important}.prow small{font-size:10px!important}.prow button{min-height:38px!important;padding:6px 10px!important;font-size:11px!important}' +
      '.sigbox{padding:8px!important;margin-top:8px!important}#sigPad{display:none!important}.sigbox>label:nth-of-type(2){display:none!important}.viewer img,.viewer video{max-height:58vh!important;object-fit:contain!important}' +
      '#dlgShare .actions,#dlgSettings .actions{grid-template-columns:repeat(2,minmax(0,1fr))!important}' +
      '#btnFull,#sigClear,#sigSave{display:none!important}' +
      '}' +
      '.mm-tv-stepper{display:grid;grid-template-columns:40px 58px 40px;align-items:center;justify-content:center;gap:6px;margin:4px auto 8px!important;direction:ltr;width:max-content;max-width:100%}' +
      '.mm-tv-step-btn{width:40px!important;height:38px!important;min-width:40px!important;min-height:38px!important;padding:0!important;border:0!important;border-radius:9px!important;background:#116eb5!important;color:#fff!important;font-size:22px!important;font-weight:900!important;line-height:1!important}' +
      '.mm-tv-step-val{min-width:58px!important;padding:7px 5px!important;border:1px solid #d9e5ef!important;border-radius:9px!important;background:#fff!important;color:#16324a!important;text-align:center!important;font:700 14px/1.2 system-ui,sans-serif!important}' +
      'input[type="range"][data-mm-tv-step-id]{position:absolute!important;opacity:0!important;pointer-events:none!important;width:1px!important;height:1px!important;margin:0!important}' +
      '@media (min-width:900px){button,select,input[type="button"],input[type="submit"]{min-height:46px}}';
    document.head.appendChild(css);

    // Nov 29: one-screen TV layout (no scrolling): big picture, two big capture buttons,
    // one row of tools, one row of adjusters, patient + gallery on the side.
    var lay = document.createElement('style');
    lay.id = 'mmTvLayout';
    lay.textContent = "@media (min-width:900px){html,body{height:100vh!important;overflow:hidden!important;background:#eef4fa!important}body{display:flex!important;flex-direction:column!important}header{position:relative!important;flex:0 0 auto!important;height:60px!important;min-height:0!important;padding:0 16px!important;display:flex!important;flex-wrap:nowrap!important;align-items:center!important;gap:14px!important;background:linear-gradient(90deg,#0a4f95,#1488d8)!important;box-shadow:0 2px 10px rgba(10,63,125,.25)!important}.brand{flex:0 0 auto!important;order:0!important;gap:10px!important;align-items:center!important}.logo{width:42px!important;height:42px!important}.brand h1{font-size:17px!important;line-height:1.2!important;white-space:nowrap!important}.brand small{display:none!important}.chips{order:1!important;flex:1 1 auto!important;display:flex!important;flex-wrap:nowrap!important;justify-content:flex-start!important;align-items:center!important;gap:8px!important;margin:0!important}.chips>*{height:40px!important;min-height:40px!important;margin:0!important}.chips .seg{padding:3px!important}.chips .seg button{height:34px!important;min-height:34px!important;padding:0 12px!important;font-size:13px!important}.chip{padding:0 12px!important;font-size:12px!important}#btnPatients,#btnSettings,#btnLang{min-width:0!important;padding:0 16px!important;font-size:14px!important;font-weight:700!important;white-space:nowrap!important}#btnLang{display:none!important}img.bes{order:2!important;height:20px!important;margin-inline-start:auto!important;opacity:.95}main{flex:1 1 auto!important;min-height:0!important;display:grid!important;grid-template-columns:minmax(0,1fr) 340px!important;grid-template-rows:minmax(0,1fr)!important;gap:12px!important;padding:12px!important;align-items:stretch!important;overflow:hidden!important}main>section.card{display:flex!important;flex-direction:column!important;min-height:0!important;height:100%!important;padding:12px!important;gap:10px!important;overflow:hidden!important}.stage{flex:1 1 auto!important;min-height:0!important;width:100%!important;max-width:none!important;max-height:none!important;height:auto!important;aspect-ratio:auto!important;margin:0!important;border-radius:14px!important;background:#05080d!important}.stage video,.stage canvas,.stage img{width:100%!important;height:100%!important;object-fit:contain!important}.placeholder b{font-size:20px!important}main>section.card>.toolbar{flex:0 0 auto!important;display:grid!important;grid-template-columns:1fr 1fr!important;gap:10px!important;margin:0!important}.mainbtns{display:contents!important}#btnSnap,#btnRec{width:100%!important;height:54px!important;min-height:54px!important;font-size:18px!important;font-weight:800!important;justify-content:center!important;border-radius:14px!important}#toolsBox{flex:0 0 auto!important;margin:0!important;padding:0!important;border:0!important;background:none!important}#toolsBox>summary{display:none!important}#toolsBox>.toolbar{display:grid!important;grid-template-columns:repeat(7,minmax(0,1fr))!important;grid-auto-rows:42px!important;gap:8px!important;margin:0 0 10px!important}#toolsBox>.toolbar button{width:100%!important;height:42px!important;min-height:42px!important;padding:0 6px!important;font-size:13px!important;justify-content:center!important;white-space:nowrap!important;border-radius:11px!important}#toolsBox>.toolbar .sep,#btnFull,#btnRescan,#camQuick{display:none!important}.sliders{display:grid!important;grid-template-columns:repeat(4,minmax(0,1fr)) 1.15fr!important;gap:8px!important;margin:0!important}.sliders>div{padding:6px 4px 4px!important;border-radius:11px!important;border:1px solid #d8e6f3!important;background:#f7fbff!important}.sliders label{font-size:12px!important;font-weight:700!important;margin:0 0 4px!important;white-space:nowrap!important;overflow:hidden!important;text-overflow:ellipsis!important}.mm-tv-stepper{margin:0 auto!important;grid-template-columns:38px 54px 38px!important}.mm-tv-step-btn{width:38px!important;height:36px!important;min-height:36px!important}.sliders #devBtnSeg{display:grid!important;grid-template-columns:1fr 1fr!important;align-content:center!important;gap:4px!important;padding:6px!important;margin:0!important;border-radius:11px!important;border:1px solid #d8e6f3!important;background:#f7fbff!important;height:auto!important}.sliders #devBtnSeg>span{grid-column:1/-1!important;font-size:12px!important;font-weight:700!important;text-align:center!important;width:auto!important;color:#2b4a66!important}.sliders #devBtnSeg>button{height:34px!important;min-height:34px!important;font-size:13px!important;justify-content:center!important;padding:0 8px!important}p.kbdhint,.kbdhint,footer,.hint{display:none!important}aside{display:flex!important;flex-direction:column!important;min-height:0!important;height:100%!important;gap:12px!important;overflow:hidden!important}aside>.card{margin:0!important;padding:12px!important}aside>.card:first-child{flex:0 0 auto!important}aside>.card:last-child{flex:1 1 auto!important;min-height:0!important;display:flex!important;flex-direction:column!important}.side h2{font-size:15px!important;margin:0 0 8px!important;align-items:center!important}.side h2 button{height:36px!important;min-height:36px!important;padding:0 12px!important;font-size:13px!important}.patient{padding:10px 12px!important;border-radius:12px!important}.patient b{font-size:16px!important}.gallery{flex:1 1 auto!important;min-height:0!important;max-height:none!important;overflow:auto!important;grid-template-columns:repeat(3,minmax(0,1fr))!important;gap:6px!important;align-content:start!important}.gallery .empty{grid-column:1/-1!important;display:flex!important;align-items:center!important;justify-content:center!important;min-height:90px!important;font-size:13px!important;border:2px dashed #d3e2f0!important;border-radius:12px!important;color:#6b8299!important}.actions{flex:0 0 auto!important;display:grid!important;grid-template-columns:repeat(3,minmax(0,1fr))!important;gap:6px!important;margin-top:10px!important}.actions button,.actions .upl{width:100%!important;height:44px!important;min-height:44px!important;padding:0 4px!important;font-size:12px!important;line-height:1.15!important;justify-content:center!important;text-align:center!important;white-space:normal!important;border-radius:10px!important}}@media (min-width:900px) and (max-width:1100px){header{height:52px!important;gap:8px!important;padding:0 10px!important}.brand h1{font-size:14px!important}.logo{width:34px!important;height:34px!important}.chips>*{height:34px!important;min-height:34px!important}.chips .seg button{height:28px!important;min-height:28px!important;font-size:12px!important;padding:0 8px!important}#btnPatients,#btnSettings{padding:0 10px!important;font-size:12px!important}img.bes{display:none!important}.side h2 button{white-space:nowrap!important;font-size:11px!important;padding:0 8px!important}.side h2{font-size:13px!important}main{grid-template-columns:minmax(0,1fr) 270px!important;gap:8px!important;padding:8px!important}main>section.card{padding:8px!important;gap:8px!important}#btnSnap,#btnRec{height:44px!important;min-height:44px!important;font-size:15px!important}#toolsBox>.toolbar{gap:5px!important;grid-auto-rows:36px!important;margin-bottom:6px!important}#toolsBox>.toolbar button{height:36px!important;min-height:36px!important;font-size:11px!important;padding:0 2px!important}.sliders{gap:5px!important}.sliders label{font-size:10px!important}.mm-tv-stepper{grid-template-columns:28px 40px 28px!important;gap:3px!important}.mm-tv-step-btn{width:28px!important;min-width:28px!important;height:30px!important;min-height:30px!important;font-size:18px!important}.mm-tv-step-val{min-width:40px!important;padding:5px 2px!important;font-size:12px!important}.sliders #devBtnSeg>button{height:30px!important;min-height:30px!important;font-size:11px!important}.actions button,.actions .upl{height:38px!important;min-height:38px!important;font-size:11px!important}}";
    document.head.appendChild(lay);
    var tidyTvLayout = function () {
      var seg = document.getElementById('devBtnSeg'), sl = document.querySelector('#toolsBox .sliders');
      if (seg && sl && seg.parentNode !== sl) sl.appendChild(seg);
      var tb = document.getElementById('toolsBox');
      if (tb && !tb.open) tb.open = true;
    };
    tidyTvLayout();
    setTimeout(tidyTvLayout, 800);

    var fire = function (el, type) {
      try { el.dispatchEvent(new Event(type, { bubbles:true })); } catch (e) {}
    };

    var updateStepper = function (input) {
      var id = input.getAttribute('data-mm-tv-step-id');
      if (!id) return;
      var out = document.querySelector('[data-mm-tv-step-val="' + id + '"]');
      if (out) out.textContent = input.value;
    };

    var stepValue = function (input, dir) {
      try {
        if (dir > 0 && input.stepUp) input.stepUp();
        else if (dir < 0 && input.stepDown) input.stepDown();
        else throw new Error('no step api');
      } catch (e) {
        var cur = parseFloat(input.value || '0');
        var step = parseFloat(input.step || '');
        if (!isFinite(step) || step === 0) step = input.type === 'range' ? 1 : 1;
        var next = cur + (dir * step);
        var min = parseFloat(input.min || ''), max = parseFloat(input.max || '');
        if (isFinite(min)) next = Math.max(min, next);
        if (isFinite(max)) next = Math.min(max, next);
        input.value = String(next);
      }
      fire(input, 'input');
      fire(input, 'change');
      updateStepper(input);
    };

    var addStepper = function (input) {
      if (!input || input.disabled || input.readOnly || input.getAttribute('data-mm-tv-step-id')) return;
      if (input.type !== 'range') return;
      var id = 'mmstep' + Math.random().toString(36).slice(2, 9);
      input.setAttribute('data-mm-tv-step-id', id);
      // On TV the physical slider/number input is display-only. Remote control
      // lands on the explicit minus/plus buttons instead of a touch-oriented slider.
      input.setAttribute('tabindex', '-1');

      var wrap = document.createElement('span');
      wrap.className = 'mm-tv-stepper';
      wrap.setAttribute('data-mm-tv-stepper', id);

      var minus = document.createElement('button');
      minus.type = 'button';
      minus.className = 'mm-tv-step-btn';
      minus.textContent = '−';
      minus.setAttribute('aria-label', 'تقليل القيمة');
      minus.onclick = function (e) { e.preventDefault(); stepValue(input, -1); };

      var val = document.createElement('span');
      val.className = 'mm-tv-step-val';
      val.setAttribute('data-mm-tv-step-val', id);
      val.textContent = input.value;

      var plus = document.createElement('button');
      plus.type = 'button';
      plus.className = 'mm-tv-step-btn';
      plus.textContent = '+';
      plus.setAttribute('aria-label', 'زيادة القيمة');
      plus.onclick = function (e) { e.preventDefault(); stepValue(input, 1); };

      wrap.appendChild(minus);
      wrap.appendChild(val);
      wrap.appendChild(plus);
      if (input.parentNode) input.parentNode.insertBefore(wrap, input.nextSibling);
      input.addEventListener('input', function () { updateStepper(input); });
      input.addEventListener('change', function () { updateStepper(input); });
    };

    var makeFocusable = function (root) {
      root = root && root.querySelectorAll ? root : document;
      var q = 'button,a[href],input,select,textarea,[role="button"],[onclick],.item,.upl';
      var list = [];
      if (root.matches && root.matches(q)) list.push(root);
      Array.prototype.push.apply(list, root.querySelectorAll(q));
      Array.prototype.forEach.call(list, function (el) {
        if (el.disabled || el.getAttribute('aria-hidden') === 'true') return;
        if (!el.hasAttribute('tabindex')) el.setAttribute('tabindex', '0');
        if (el.classList && el.classList.contains('item')) el.setAttribute('role','button');
        if (el.classList && el.classList.contains('upl')) el.setAttribute('role','button');
      });
      if (root.matches && root.matches('input[type="range"]')) addStepper(root);
      Array.prototype.forEach.call(root.querySelectorAll('input[type="range"]'), addStepper);
    };

    var visibleFocusables = function () {
      var q = 'button:not([disabled]),a[href],input:not([disabled]):not([data-mm-tv-step-id]),select:not([disabled]),textarea:not([disabled]),[role="button"],[onclick],.item,.upl';
      // an open dialog is modal: only move inside it
      var scope = document.querySelector('dialog[open]') || document;
      return Array.prototype.filter.call(scope.querySelectorAll(q), function (el) {
        var r = el.getBoundingClientRect();
        var st = getComputedStyle(el);
        return r.width > 4 && r.height > 4 && st.display !== 'none' && st.visibility !== 'hidden';
      });
    };

    var center = function (el) {
      var r = el.getBoundingClientRect();
      return { x:r.left + r.width/2, y:r.top + r.height/2 };
    };

    var spatialMove = function (key) {
      var items = visibleFocusables();
      if (!items.length) return false;
      var cur = document.activeElement;
      if (items.indexOf(cur) < 0) {
        items[0].focus();
        try { items[0].scrollIntoView({block:'center', inline:'nearest'}); } catch (e) {}
        return true;
      }
      var c = center(cur), best = null, bestScore = 1e12;
      items.forEach(function (el) {
        if (el === cur) return;
        var p = center(el), dx = p.x - c.x, dy = p.y - c.y;
        var main, cross;
        if (key === 'ArrowRight') { if (dx <= 6) return; main = dx; cross = Math.abs(dy); }
        else if (key === 'ArrowLeft') { if (dx >= -6) return; main = -dx; cross = Math.abs(dy); }
        else if (key === 'ArrowDown') { if (dy <= 6) return; main = dy; cross = Math.abs(dx); }
        else { if (dy >= -6) return; main = -dy; cross = Math.abs(dx); }
        var score = main + cross * 2.2;
        if (score < bestScore) { bestScore = score; best = el; }
      });
      if (!best) return false;
      best.focus();
      try { best.scrollIntoView({block:'center', inline:'nearest', behavior:'smooth'}); } catch (e) {}
      return true;
    };

    document.addEventListener('keydown', function (e) {
      var el = document.activeElement;
      if ((e.key === 'ArrowLeft' || e.key === 'ArrowRight') &&
          el && el.type === 'range') {
        e.preventDefault();
        stepValue(el, e.key === 'ArrowRight' ? 1 : -1);
        return;
      }
      if (e.key === 'Enter' && el && el.classList && el.classList.contains('upl')) {
        e.preventDefault();
        var fi = el.querySelector('input[type="file"]');
        try { fi && fi.click(); } catch (x) {}
        return;
      }
      if (e.key === 'Enter' && el && el.classList && el.classList.contains('item')) {
        e.preventDefault();
        if (e.repeat) return;
        var now = Date.now();
        if (el.__mmLastEnter && now - el.__mmLastEnter < 450) {
          el.__mmLastEnter = 0;
          try { el.dispatchEvent(new MouseEvent('dblclick',{bubbles:true})); } catch (x) {}
        } else {
          el.__mmLastEnter = now;
          setTimeout(function(){
            if (el.__mmLastEnter) {
              el.__mmLastEnter = 0;
              try { el.click(); } catch (x) {}
            }
          }, 470);
        }
        return;
      }
      if (e.key === 'Enter' && el && el.matches &&
          el.matches('[role="button"],[onclick]') && el.tagName !== 'BUTTON' && el.tagName !== 'A') {
        e.preventDefault();
        try { el.click(); } catch (x) {}
        return;
      }
      if (e.key === 'ArrowUp' || e.key === 'ArrowDown' ||
          e.key === 'ArrowLeft' || e.key === 'ArrowRight') {
        if (el && el.tagName === 'SELECT' && (e.key === 'ArrowUp' || e.key === 'ArrowDown')) return;
        if (el && (el.type === 'text' || el.tagName === 'TEXTAREA') &&
            (e.key === 'ArrowLeft' || e.key === 'ArrowRight')) return;
        if (spatialMove(e.key)) e.preventDefault();
      }
    }, true);

    makeFocusable(document);

    // The Android TV build has one fixed UVC scope. Browser camera selectors only
    // add noise on TV, so keep the useful clinic/report settings and hide these.
    ['camSel','resSel'].forEach(function(id){
      var el=document.getElementById(id);
      if(el){ el.style.display='none'; var p=el.previousElementSibling; if(p&&p.tagName==='LABEL') p.style.display='none'; }
    });

    document.querySelectorAll('dialog').forEach(function(dlg){
      var ob = new MutationObserver(function(){
        if(dlg.open){
          makeFocusable(dlg);
          setTimeout(function(){
            // first field, else first action button – never the × close button
            var f = dlg.querySelector('input:not([type=file]):not([type=hidden]):not([disabled]):not([data-mm-tv-step-id]),select:not([disabled]),textarea:not([disabled])');
            if(!f){
              var bs = dlg.querySelectorAll('button:not([disabled]),.upl');
              for(var i=0;i<bs.length;i++){ if((bs[i].textContent||'').trim()!=='×'){ f=bs[i]; break; } }
              if(!f) f = bs[0];
            }
            if(f) try{f.focus();}catch(e){}
          },60);
        }
      });
      ob.observe(dlg,{attributes:true,attributeFilter:['open']});
    });

    var mo = new MutationObserver(function (muts) {
      muts.forEach(function (m) {
        Array.prototype.forEach.call(m.addedNodes || [], function (n) {
          if (n && n.nodeType === 1) {
            if (n.matches && n.matches('input[type="range"]')) addStepper(n);
            makeFocusable(n);
          }
        });
      });
    });
    mo.observe(document.body, { childList:true, subtree:true });

    window.__mmTvFocusFirst = function () {
      makeFocusable(document);
      var items = visibleFocusables();
      if (items.length) {
        items[0].focus();
        try { items[0].scrollIntoView({block:'center', inline:'nearest'}); } catch (e) {}
      }
    };
  };

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', installTvMode, { once:true });
  } else {
    installTvMode();
  }

  /* ---------------- files: save / share ---------------- */
  var b64of = function (blob) {
    return new Promise(function (res, rej) {
      var fr = new FileReader();
      fr.onload = function () { var s = String(fr.result); res(s.slice(s.indexOf(',') + 1)); };
      fr.onerror = rej; fr.readAsDataURL(blob);
    });
  };
  var sendBlob = async function (blob, name) {
    var id = Math.random().toString(36).slice(2) + Date.now().toString(36);
    N.fileBegin(id, name || 'file', blob.type || '');
    var CH = 512 * 1024;
    for (var o = 0; o < blob.size; o += CH) N.fileChunk(id, await b64of(blob.slice(o, o + CH)));
    N.fileEnd(id);
    return id;
  };
  var saveUrl = function (href, name) {
    fetch(href).then(function (r) { return r.blob(); })
      .then(function (b) { return sendBlob(b, name); })
      .then(function (id) { N.saveFiles(id); })
      .catch(function () { N.toast('مقدرتش أحفظ الملف'); });
  };
  var handleAnchor = function (a) {
    var h = a.href || '';
    if (a.hasAttribute('download') && /^(blob:|data:)/.test(h)) { saveUrl(h, a.getAttribute('download') || 'file'); return true; }
    if (/^(https?:|mailto:|tel:|whatsapp:)/.test(h) && h.indexOf(location.origin) !== 0) { N.openExternal(h); return true; }
    return false;
  };
  var _click = HTMLAnchorElement.prototype.click;
  HTMLAnchorElement.prototype.click = function () { if (!handleAnchor(this)) return _click.call(this); };
  document.addEventListener('click', function (e) {
    var a = e.target && e.target.closest && e.target.closest('a[href]');
    if (a && handleAnchor(a)) e.preventDefault();
  }, true);

  var share = async function (d) {
    d = d || {};
    var ids = [];
    var files = d.files || [];
    for (var i = 0; i < files.length; i++) ids.push(await sendBlob(files[i], files[i].name));
    if (!ids.length) {
      var txt = [d.title, d.text, d.url].filter(Boolean).join('\n');
      N.openExternal('https://wa.me/?text=' + encodeURIComponent(txt));
      return;
    }
    N.shareFiles(ids.join(','), d.title || '');
  };
  try { Object.defineProperty(navigator, 'share', { value: share, configurable: true }); } catch (e) {}
  try { Object.defineProperty(navigator, 'canShare', { value: function () { return true; }, configurable: true }); } catch (e) {}


  /* ---------------- patient file on the doctor's phone (QR) ----------------
     The box shows a QR code; the doctor's phone (same Wi-Fi) opens the patient's photos/videos,
     edits the patient's details + diagnosis and signs. Saving comes back here via __mmQrSave. */
  var qrSent = {};               // media id -> native file id (each file is sent to Android once)
  var qrPid = null;
  var P = function () { return window.__mmPageApi || null; };
  var pageReady = function () { return !!P(); };
  var qrCurrent = function () { try { return P().current(); } catch (e) { return null; } };
  var qrStyle = function () {
    if (document.getElementById('mmQrCss')) return;
    var st = document.createElement('style'); st.id = 'mmQrCss';
    /* Only the QR button stays under the scope picture: the photo/record buttons, the picture tools and the
       file buttons move to the doctor's phone (the scope's own button still takes photos/videos). */
    st.textContent = '#mmQrBtn{flex:0 0 auto!important;width:100%!important;height:56px!important;min-height:56px!important;background:#ffc233!important;color:#0a3f7d!important;border:0!important;font-size:19px!important;font-weight:800!important;white-space:nowrap!important;border-radius:14px!important;justify-content:center!important}'
      + 'html body main>section.card>.toolbar,html body #toolsBox,html body aside .actions,html body p.kbdhint{display:none!important}'
      + '#mmQrBtn:focus{outline:4px solid #fff!important;outline-offset:2px}'
      + '#mmQr{position:fixed;inset:0;z-index:100000;background:rgba(5,20,40,.82);display:flex;align-items:center;justify-content:center;direction:rtl;font:16px/1.5 system-ui,sans-serif}'
      + '#mmQr .box{background:#fff;border-radius:22px;padding:22px 26px;display:flex;gap:26px;align-items:center;max-width:94vw}'
      + '#mmQr img{width:min(46vh,360px);height:min(46vh,360px);image-rendering:pixelated;border-radius:12px}'
      + '#mmQr h3{margin:0 0 6px;color:#0a3f7d;font-size:22px}#mmQr p{margin:6px 0;color:#2b4a66}'
      + '#mmQr ol{margin:8px 0 14px;padding-inline-start:20px;color:#2b4a66}#mmQr .url{direction:ltr;font-size:13px;color:#6b8299;word-break:break-all}'
      + '#mmQr button{font:inherit;font-weight:800;border:0;border-radius:12px;padding:11px 18px;margin-inline-end:8px;background:#116eb5;color:#fff}'
      + '#mmQr button.ghost{background:#e6f0fa;color:#0a3f7d}#mmQr button:focus{outline:4px solid #ffc233;outline-offset:2px}';
    document.head.appendChild(st);
  };
  var qrClose = function (stopLink) {
    var o = document.getElementById('mmQr'); if (o) o.remove();
    if (stopLink) { try { N.qrClose(); } catch (e) {} qrPid = null; N.toast('الرابط اتقفل على الموبايل'); }
    var b = document.getElementById('mmQrBtn'); if (b) b.focus();
  };
  var qrShow = function (html) {
    qrStyle();
    var o = document.getElementById('mmQr');
    if (!o) {
      o = document.createElement('div'); o.id = 'mmQr';
      o.addEventListener('keydown', function (e) { if (e.key === 'Escape' || e.keyCode === 4) { e.preventDefault(); qrClose(false); } });
      document.body.appendChild(o);
    }
    o.innerHTML = '<div class="box">' + html + '</div>';
    var f = o.querySelector('button'); if (f) f.focus();
    return o;
  };
  var qrPayload = async function (p) {
    if (!p) return { pid: '', files: [] };
    var items = (await P().byPatient(p.id)).sort(function (a, b) { return a.createdAt - b.createdAt; });
    var files = [];
    for (var i = 0; i < items.length; i++) {
      var m = items[i];
      var name;
      try { name = P().fileName(m); } catch (e) { name = m.id + '.' + (m.ext || 'jpg'); }
      if (!qrSent[m.id]) qrSent[m.id] = await sendBlob(m.blob, name);
      files.push({ id: qrSent[m.id], name: name, type: m.type, mime: (m.blob && m.blob.type) || '' });
    }
    var doc = '', sign = '';
    try { doc = P().S.doctor || ''; sign = P().S.sign || ''; } catch (e) {}
    return { pid: p.id, name: p.name || '', age: p.age || '', sex: p.sex || '', phone: p.phone || '',
             notes: p.notes || '', doctor: doc, sign: sign, files: files };
  };
  var openPatientQr = async function () {
    if (!pageReady()) { N.toast('استنى لحد ما الشاشة تحمّل'); return; }
    var p = qrCurrent();
    qrShow('<div><h3>📱 ملف المريض على الموبايل</h3><p>جاري التجهيز…</p></div>');
    try {
      var r = JSON.parse(N.qrOpen(JSON.stringify(await qrPayload(p))));
      if (!r.ok) {
        if (r.err === 'hotspot') { qrClose(false); N.toast('مفيش راوتر: البوكس بيشغّل شبكته… ثواني'); return; }
        var why = r.err === 'noip' ? 'البوكس مش متوصل بشبكة واي فاي أو كابل نت.' : 'مقدرتش أشغّل الرابط. جرّب تاني.';
        qrShow('<div><h3>📱 ملف المريض على الموبايل</h3><p>' + why + '</p><button class="ghost" data-x>رجوع</button></div>');
      } else {
        qrPid = p ? p.id : null;
        var esc = function (t) { return String(t || '').replace(/[&<>"]/g, function (c) { return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]; }); };
        qrShow('<img alt="QR" src="' + r.qr + '"><div><h3>📱 ' + (p ? esc(p.name) : 'التحكم من الموبايل') + '</h3>'
          + '<ol><li>وصّل الموبايل بنفس الواي فاي بتاع البوكس.</li><li>افتح الكاميرا وصوّر الكود.</li>'
          + '<li>من الموبايل: صوّر وسجّل فيديو، وظبّط الإضاءة والتكبير والتدوير.</li>'
          + (p ? '<li>وكمان الصور والفيديوهات تحفظها وتشيرها، وبيانات المريض والتشخيص والإمضاء، ودوس «حفظ».</li>' : '<li>افتح جلسة مريض الأول لو عايز ملفه يظهر على الموبايل.</li>') + '</ol>'
          + '<p class="url">' + esc(r.url) + '</p><p style="font-size:13px">الرابط بيقفل لوحده لو فضل نص ساعة من غير استخدام. أي حد على نفس الشبكة معاه الكود يقدر يفتحه.</p>'
          + '<button data-x>رجوع</button><button class="ghost" data-stop>قفل الرابط</button></div>');
      }
    } catch (e) {
      qrShow('<div><h3>📱 ملف المريض على الموبايل</h3><p>حصلت مشكلة. جرّب تاني.</p><button class="ghost" data-x>رجوع</button></div>');
    }
    var o = document.getElementById('mmQr');
    if (o) {
      var x = o.querySelector('[data-x]'); if (x) x.onclick = function () { qrClose(false); };
      var sp = o.querySelector('[data-stop]'); if (sp) sp.onclick = function () { qrClose(true); };
    }
  };
  window.__mmQrSave = async function (json) {
    try {
      var d = JSON.parse(json);
      var cur = qrCurrent();
      var p = (cur && cur.id === qrPid) ? cur : (qrPid ? await P().getOne('patients', qrPid) : null);
      if (!p) { N.toast('المريض ده مش موجود على الجهاز'); return; }
      ['name', 'age', 'sex', 'phone', 'notes'].forEach(function (k) { if (d[k] !== undefined) p[k] = d[k]; });
      if (!p.name) p.name = 'مريض بدون اسم';
      p.updatedAt = Date.now();
      await P().put('patients', p);
      var S = P().S, store = P().store;
      if (d.doctor !== undefined) { S.doctor = d.doctor; store.set('doctor', S.doctor); var dn = document.getElementById('docName'); if (dn) dn.value = S.doctor; }
      if (d.sign !== undefined) { S.sign = d.sign || null; store.set('sign', S.sign); }
      if (cur && cur.id === p.id) { try { P().renderPatient(); } catch (e) {} }
      try { N.qrOpen(JSON.stringify(await qrPayload(p))); } catch (e) {} // phone sees the saved data on reload
      N.toast('✔ اتحفظت بيانات ' + p.name + ' من الموبايل');
    } catch (e) { N.toast('مقدرتش أحفظ البيانات اللي جت من الموبايل'); }
  };
  /* Remote control from the phone page: click a whitelisted exam-screen control or step a slider. Returns state. */
  var QR_CLICK = { btnSnap: 1, btnRec: 1, btnFreeze: 1, btnRotate: 1, btnFlip: 1, btnFlipV: 1, btnWB: 1, btnStab: 1, btnViewReset: 1, btnMic: 1 };
  var QR_SLIDE = { sBright: 1, sContrast: 1, sSat: 1, sZoom: 1 };
  /* 0–100 on the phone, with the normal picture (100 on the slider) at 50; zoom starts at 0. */
  var qrPct = function (e, v) {
    var lo = +e.min, hi = +e.max, n = Math.max(lo, Math.min(hi, 100));
    if (n <= lo) return (v - lo) * 100 / (hi - lo);
    return v <= n ? (v - lo) * 50 / (n - lo) : 50 + (v - n) * 50 / (hi - n);
  };
  var qrRaw = function (e, pc) {
    var lo = +e.min, hi = +e.max, n = Math.max(lo, Math.min(hi, 100));
    pc = Math.max(0, Math.min(100, pc));
    if (n <= lo) return lo + pc * (hi - lo) / 100;
    return pc <= 50 ? lo + pc * (n - lo) / 50 : n + (pc - 50) * (hi - n) / 50;
  };
  var qrState = function () {
    var o = {}, el = function (i) { return document.getElementById(i); };
    // shown on the phone as 0–100 (percent of the slider's range), as the doctor asked
    Object.keys(QR_SLIDE).forEach(function (k) { var e = el(k); if (e) o[k] = Math.round(qrPct(e, +e.value)); });
    var rec = el('btnRec'), fr = el('btnFreeze'), mic = el('btnMic');
    if (rec) o.rec = /إيقاف|⏹|stop/i.test(rec.textContent) || rec.classList.contains('on') || rec.classList.contains('active');
    if (fr) o.freeze = fr.classList.contains('on') || fr.classList.contains('active') || /إلغاء|فك|رجوع/.test(fr.textContent);
    if (mic) o.mic = mic.textContent.trim();
    var dv = document.querySelector('#devBtnSeg button.on, #devBtnSeg button.active, #devBtnSeg button[aria-pressed="true"]');
    if (dv) o.dev = dv.getAttribute('data-b');
    var c = el('count'); if (c) o.n = parseInt(c.textContent, 10) || 0;
    var cp = qrCurrent(); o.pid = cp ? cp.id : '';
    return o;
  };
  var qrRefreshSoon = function () {
    [1500, 4000].forEach(function (ms) {
      setTimeout(async function () { try { var p = qrCurrent(); if (p) N.qrOpen(JSON.stringify(await qrPayload(p))); } catch (e) {} }, ms);
    });
  };
  /* Saved patients for the phone (old files). IndexedDB is async, so the list is refreshed in the
     background and the phone asks again a moment later. */
  var qrList = null, qrListBusy = false;
  var idbAllPatients = function () {   // fallback when the page helpers are older than this build
    return new Promise(function (ok, no) {
      var rq = indexedDB.open('besdata-scope');
      rq.onerror = function () { no(rq.error); };
      rq.onsuccess = function () {
        try { var g = rq.result.transaction('patients', 'readonly').objectStore('patients').getAll();
              g.onsuccess = function () { ok(g.result || []); }; g.onerror = function () { no(g.error); }; } catch (e) { no(e); }
      };
    });
  };
  var refreshList = async function () {
    if (qrListBusy) return;
    qrListBusy = true;
    try {
      var all = (P().all ? await P().all('patients') : await idbAllPatients()).sort(function (a, b) { return (b.updatedAt || 0) - (a.updatedAt || 0); }).slice(0, 300);
      qrList = all.map(function (p) { return { id: p.id, name: p.name || '', age: p.age || '', phone: p.phone || '', at: p.updatedAt || p.createdAt || 0 }; });
    } catch (e) {}
    qrListBusy = false;
  };
  window.__mmQrCmd = function (json) {
    try {
      var d = JSON.parse(json), e;
      if (d.a === 'list') { refreshList(); var st0 = qrState(); st0.list = qrList; return JSON.stringify(st0); }
      if (d.a === 'delpt' && d.id) {
        // delete the patient record and all its media from the box (asked and confirmed on the phone)
        (function () {
          var rq = indexedDB.open('besdata-scope');
          rq.onsuccess = function () {
            try {
              var db = rq.result, t = db.transaction(['patients', 'media'], 'readwrite');
              t.objectStore('patients').delete(d.id);
              var ms = t.objectStore('media'), cur = ms.index('patientId').openCursor(IDBKeyRange.only(d.id));
              cur.onsuccess = function () { var c = cur.result; if (c) { ms.delete(c.primaryKey); c.continue(); } };
              t.oncomplete = function () {
                try { N.deletePatientCopies && N.deletePatientCopies(d.id); } catch (x) {}
                qrList = (qrList || []).filter(function (z) { return z.id !== d.id; });
                var open = P().current && P().current();
                if (qrPid === d.id || (open && open.id === d.id)) {
                  qrPid = null;
                  try { P().store.set('patientId', ''); } catch (x) {}
                  setTimeout(function () { location.reload(); }, 300);   // no session on a deleted file
                } else { try { P().renderGallery && P().renderGallery(); } catch (x) {} }
                N.toast('اتمسح ملف المريض');
              };
            } catch (x) {}
          };
        })();
      }
      if (d.a === 'openpt' && d.id) {
        (async function () {
          try {
            var p = await P().getOne('patients', d.id);
            if (!p) return;
            P().open(p); qrPid = p.id;
            N.qrOpen(JSON.stringify(await qrPayload(p)));
          } catch (x) {}
        })();
      }
      if (d.a === 'click' && QR_CLICK[d.id]) {
        e = document.getElementById(d.id); if (e) e.click();
        if (d.id === 'btnSnap' || d.id === 'btnRec') qrRefreshSoon();
      } else if (d.a === 'click' && /^dev:(photo|video)$/.test(d.id || '')) {
        e = document.querySelector('#devBtnSeg button[data-b="' + d.id.slice(4) + '"]'); if (e) e.click();
      } else if (d.a === 'newpt' && d.name) {
        // save the patient record directly (all fields), then make it the open session
        (async function () {
          try {
            var now = Date.now();
            var p = { id: now.toString(36) + Math.random().toString(36).slice(2, 7), name: String(d.name).slice(0, 200),
                      age: String(d.age || '').slice(0, 10), sex: String(d.sex || '').slice(0, 20), phone: String(d.phone || '').slice(0, 40),
                      notes: String(d.notes || '').slice(0, 4000), createdAt: now, updatedAt: now };
            await P().put('patients', p);
            if (P().open) P().open(p);
            qrPid = p.id; qrList = null; refreshList();
            N.qrOpen(JSON.stringify(await qrPayload(p)));
            N.toast('✔ مريض جديد من الموبايل: ' + p.name);
          } catch (x) { N.toast('مقدرتش أسجّل المريض'); }
        })();
      } else if (d.a === 'step' && QR_SLIDE[d.id]) {
        e = document.getElementById(d.id);
        if (e) {
          var v = Math.round(qrRaw(e, Math.round(qrPct(e, +e.value)) + (+d.d || 0)));   // the phone steps on its 0–100 scale
          e.value = v;
          e.dispatchEvent(new Event('input', { bubbles: true }));
          e.dispatchEvent(new Event('change', { bubbles: true }));
        }
      }
      return JSON.stringify(qrState());
    } catch (x) { return '{}'; }
  };
  /* The box's own scope screen has a native QR button: build the payload here and let Android show the code. */
  window.__mmQrNative = async function () {
    try {
      var p = pageReady() ? qrCurrent() : null;
      var r = JSON.parse(N.qrOpen(JSON.stringify(await qrPayload(p))));
      qrPid = p ? p.id : null;
      r.name = p ? (p.name || '') : '';
      N.qrShow(JSON.stringify(r));
    } catch (e) { try { N.qrShow('{"ok":false}'); } catch (x) {} }
  };
  var addQrButton = function () {
    if (document.getElementById('mmQrBtn')) return;
    var snap = document.getElementById('btnSnap');
    var bar = snap && snap.closest('.toolbar');
    if (!bar) return;
    qrStyle();
    var b = document.createElement('button');
    b.id = 'mmQrBtn'; b.type = 'button'; b.textContent = '📱 التحكم وملف المريض من الموبايل (QR)';
    b.onclick = openPatientQr;
    bar.parentNode.insertBefore(b, bar);
  };
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', addQrButton, { once: true });
  else addQrButton();

  /* ---------------- report window → Android print (Save as PDF) ---------------- */
  var _open = window.open;
  window.open = function (url) {
    if (!url || url === 'about:blank') {
      var buf = '';
      var doc = {
        write: function () { buf += Array.prototype.join.call(arguments, ''); },
        writeln: function () { buf += Array.prototype.join.call(arguments, '') + '\n'; },
        open: function () { buf = ''; },
        close: function () {
          var m = buf.match(/<title>([\s\S]*?)<\/title>/i);
          N.printHtml(buf, m ? m[1] : 'Medica Mall Report');
        }
      };
      return { document: doc, print: function () {}, focus: function () {}, close: function () {} };
    }
    var abs = new URL(url, location.href).href;
    if (abs.indexOf(location.origin) === 0) return _open.apply(window, arguments);
    N.openExternal(abs);
    return null;
  };
})();
