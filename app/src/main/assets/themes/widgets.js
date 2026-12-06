// MyDS widgets: a row of widgets the driver picks (long-press the row to edit). Uses common.js
// (call, store, car). Every widget draws in the page's theme tokens (widgets.css).
//   MW.mount(el, storeKey, defaults)  — el is an absolutely placed row; height sets the size
//   MW.update(state)                  — once a second from car.on
(function () {
  var MW = window.MW = {};
  var IC = {
    music: '<path d="M9 18V5l11-2v13"/><circle cx="6" cy="18" r="3"/><circle cx="17" cy="16" r="3"/>',
    prev: '<path d="M6 5v14M19 6l-9 6 9 6z"/>', next: '<path d="M18 5v14M5 6l9 6-9 6z"/>',
    play: '<path d="M8 5l11 7-11 7z"/>', pause: '<path d="M8 5v14M16 5v14"/>',
    phone: '<path d="M5 4h4l2 5-3 2a11 11 0 0 0 5 5l2-3 5 2v4a2 2 0 0 1-2 2A16 16 0 0 1 3 6a2 2 0 0 1 2-2"/>',
    aa: '<path d="M12 3l8 18-8-5-8 5z"/>', eq: '<path d="M4 15c2-6 4-6 6 0s4 6 6 0 3-5 4-3"/>',
    car: '<path d="M3 15l2-6h14l2 6v3H3zM7 18v2M17 18v2"/>', clock: '<circle cx="12" cy="12" r="9"/><path d="M12 7v5l3 2"/>',
    sun: '<circle cx="12" cy="12" r="4"/><path d="M12 2v2M12 20v2M2 12h2M20 12h2M4.9 4.9l1.4 1.4M17.7 17.7l1.4 1.4M4.9 19.1l1.4-1.4M17.7 6.3l1.4-1.4"/>',
    moon: '<path d="M20 14A8 8 0 1 1 10 4a6 6 0 0 0 10 10z"/>',
    pcloud: '<path d="M8 6.5a3.5 3.5 0 0 1 6.6 1"/><path d="M6.5 6.2L5.4 5.1M4 9.5H2.5M10 2.5V4"/><path d="M7 20h10a4 4 0 0 0 .5-8 5.5 5.5 0 0 0-10.6 1.5A3.3 3.3 0 0 0 7 20z"/>',
    cloud: '<path d="M7 19h10a4.5 4.5 0 0 0 .6-9 6 6 0 0 0-11.6 1.6A3.7 3.7 0 0 0 7 19z"/>',
    fog: '<path d="M4 9h16M3 13h18M5 17h14"/>',
    rain: '<path d="M7 15h10a4 4 0 0 0 .5-8 5.5 5.5 0 0 0-10.6 1.5A3.3 3.3 0 0 0 7 15z"/><path d="M8 18l-1 3M12 18l-1 3M16 18l-1 3"/>',
    snow: '<path d="M7 14h10a4 4 0 0 0 .5-8 5.5 5.5 0 0 0-10.6 1.5A3.3 3.3 0 0 0 7 14z"/><path d="M8 18v.01M12 20v.01M16 18v.01M10 22v.01M14 22v.01"/>',
    storm: '<path d="M7 14h10a4 4 0 0 0 .5-8 5.5 5.5 0 0 0-10.6 1.5A3.3 3.3 0 0 0 7 14z"/><path d="M12 14l-2 4h4l-2 4"/>',
    engine: '<path d="M4 10h3l2-3h5l2 3h2v3h2v-2h1v6h-1v-2h-2v3h-3l-2 2H9l-2-2H4z"/>',
    grid: '<rect x="4" y="4" width="6" height="6" rx="1.5"/><rect x="14" y="4" width="6" height="6" rx="1.5"/><rect x="4" y="14" width="6" height="6" rx="1.5"/><rect x="14" y="14" width="6" height="6" rx="1.5"/>'
  };
  function svg(k, extra) { return '<svg viewBox="0 0 24 24"' + (extra || '') + '>' + IC[k] + '</svg>'; }
  function esc(x) { return String(x == null ? '' : x).replace(/[&<>"]/g, function (c) { return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]; }); }
  function mmss(t) { t = Math.max(0, Math.round(t || 0)); return Math.floor(t / 60) + ':' + ('0' + t % 60).slice(-2); }
  function has(v) { return v !== undefined && v !== null && v !== '' && !(typeof v === 'number' && isNaN(v)); }
  function q(el, s) { return el.querySelector(s); }
  function txt(el, s, v) { var e = q(el, s); if (e && e.textContent !== String(v)) e.textContent = v; }
  var ART = { id: undefined, url: '' };
  function art(s) { if (s.artId !== ART.id) { ART.id = s.artId; ART.url = s.artId ? (call('mediaArt') || '') : ''; } return ART.url; }
  function setArt(el, url) { if (el._art !== url) { el._art = url; el.style.backgroundImage = url ? 'url(' + url + ')' : ''; var ph = q(el, '.ph'); if (ph) ph.style.display = url ? 'none' : ''; } }
  var DAYS = ['Paz', 'Pzt', 'Sal', 'Çar', 'Per', 'Cum', 'Cmt'];
  var MONTHS = ['Ocak', 'Şubat', 'Mart', 'Nisan', 'Mayıs', 'Haziran', 'Temmuz', 'Ağustos', 'Eylül', 'Ekim', 'Kasım', 'Aralık'];
  function wxKind(c, day) {
    if (c === 0 || c === 1) return day === false ? 'moon' : 'sun';
    if (c === 2) return 'pcloud'; if (c === 3) return 'cloud'; if (c === 45 || c === 48) return 'fog';
    if (c >= 71 && c <= 77 || c === 85 || c === 86) return 'snow'; if (c >= 95) return 'storm';
    if (c >= 51) return 'rain'; return 'cloud';
  }
  function wxText(c) {
    return { 0: 'Açık', 1: 'Az bulutlu', 2: 'Parçalı bulutlu', 3: 'Kapalı', 45: 'Sisli', 48: 'Kırağılı sis', 51: 'Hafif çisenti', 53: 'Çisenti', 55: 'Yoğun çisenti',
      61: 'Hafif yağmur', 63: 'Yağmur', 65: 'Kuvvetli yağmur', 66: 'Dondurucu yağmur', 67: 'Dondurucu yağmur', 71: 'Hafif kar', 73: 'Kar', 75: 'Yoğun kar', 77: 'Kar taneleri',
      80: 'Sağanak', 81: 'Sağanak', 82: 'Şiddetli sağanak', 85: 'Kar sağanağı', 86: 'Kar sağanağı', 95: 'Gök gürültülü', 96: 'Dolu', 99: 'Dolu' }[c] || '';
  }
  // round progress arc: 300° from bottom-left through the top to bottom-right
  function pt(a, r) { a = a * Math.PI / 180; return [50 + r * Math.sin(a), 50 - r * Math.cos(a)]; }
  function arc(r) { var a = pt(210, r), b = pt(150, r); return 'M' + a[0].toFixed(2) + ' ' + a[1].toFixed(2) + 'A' + r + ' ' + r + ' 0 1 1 ' + b[0].toFixed(2) + ' ' + b[1].toFixed(2); }

  var K = {
    rplayer: { name: 'Yuvarlak player', sub: 'kapak, sanatçı, şarkı süresi halkası', ic: 'music', r: 1,
      html: function () {
        return '<div class="wrp paused"><svg class="ring" viewBox="0 0 100 100"><path class="trk" d="' + arc(46) + '" pathLength="100"/><path class="prg" d="' + arc(46) + '" pathLength="100" stroke-dasharray="0 100"/><circle class="dot" r="1.9" cx="0" cy="0"/></svg>' +
          '<div class="disc" data-a="play"><div class="ph">' + svg('music') + '</div><div class="scr"></div><div class="tx"><b></b><span></span><small></small></div><div class="pp">' + svg('play') + '</div></div>' +
          '<div class="tm"><button data-a="prev">' + svg('prev') + '</button><span class="p n">0:00</span><i></i><span class="d n">0:00</span><button data-a="next">' + svg('next') + '</button></div></div>';
      },
      update: function (el, s) {
        var f = s.dur > 0 ? Math.min(1, (s.pos || 0) / s.dur) : 0;
        q(el, '.prg').setAttribute('stroke-dasharray', (f * 100).toFixed(2) + ' 100');
        var p = pt(210 + 300 * f, 46); q(el, '.dot').setAttribute('cx', p[0].toFixed(2)); q(el, '.dot').setAttribute('cy', p[1].toFixed(2));
        txt(el, '.tx b', s.artist || (s.title ? '' : 'Çalan bir şey yok')); txt(el, '.tx span', s.title || ''); txt(el, '.tx small', s.album || s.srcLabel || '');
        txt(el, '.tm .p', mmss(s.pos)); txt(el, '.tm .d', mmss(s.dur));
        q(el, '.wrp').classList.toggle('paused', !s.playing);
        setArt(q(el, '.disc'), art(s));
      } },
    splayer: { name: 'Kare player', sub: 'kapak, kenarında ilerleme, düğmeler', ic: 'music', r: 1,
      html: function () {
        return '<div class="wsp"><div class="ph">' + svg('music') + '</div><div class="scr"></div><svg class="edge" preserveAspectRatio="none"><rect class="trk" pathLength="100"/><rect class="prg" pathLength="100" stroke-dasharray="0 100"/></svg>' +
          '<div class="tm n">0:00 / 0:00</div><div class="tx"><b></b><span></span></div>' +
          '<div class="ct"><button class="wgb" data-a="prev">' + svg('prev') + '</button><button class="wgb on" data-a="play">' + svg('play') + '</button><button class="wgb" data-a="next">' + svg('next') + '</button></div></div>';
      },
      layout: function (el, w, h) {
        var e = q(el, '.edge'); e.setAttribute('viewBox', '0 0 ' + w + ' ' + h);
        var rr = parseFloat(getComputedStyle(q(el, '.wsp')).borderTopLeftRadius) || 20;
        [].forEach.call(e.querySelectorAll('rect'), function (r) { r.setAttribute('x', 2.5); r.setAttribute('y', 2.5); r.setAttribute('width', w - 5); r.setAttribute('height', h - 5); r.setAttribute('rx', Math.max(0, rr - 2.5)); });
      },
      update: function (el, s) {
        var f = s.dur > 0 ? Math.min(1, (s.pos || 0) / s.dur) : 0;
        q(el, '.edge .prg').setAttribute('stroke-dasharray', (f * 100).toFixed(2) + ' 100');
        txt(el, '.tx b', s.title || 'Çalan bir şey yok'); txt(el, '.tx span', [s.artist, s.srcLabel].filter(has).join(' · '));
        txt(el, '.tm', mmss(s.pos) + ' / ' + mmss(s.dur));
        var b = q(el, '[data-a=play]'), k = s.playing ? 'pause' : 'play'; if (b._k !== k) { b._k = k; b.innerHTML = svg(k); }
        setArt(q(el, '.wsp'), art(s));
      } },
    aclock: { name: 'Analog saat', sub: 'tarih penceresiyle', ic: 'clock', r: 1, tick: true,
      html: function () {
        var h = '<div class="wac"><svg viewBox="0 0 200 200">';
        function pc(a, r) { a = a * Math.PI / 180; return [(100 + r * Math.sin(a)).toFixed(1), (100 - r * Math.cos(a)).toFixed(1)]; }
        for (var i = 0; i < 60; i++) { var b = i % 5 === 0, p1 = pc(i * 6, b ? 80 : 86), p2 = pc(i * 6, 92);
          h += '<line class="tk' + (b ? ' b' : '') + '" x1="' + p1[0] + '" y1="' + p1[1] + '" x2="' + p2[0] + '" y2="' + p2[1] + '"/>'; }
        [[0, '12'], [180, '6'], [270, '9']].forEach(function (n) { var p = pc(n[0], 66); h += '<text class="nm n" x="' + p[0] + '" y="' + p[1] + '">' + n[1] + '</text>'; });
        h += '<rect class="dw" x="124" y="91" width="26" height="18" rx="4"/><text class="dt" x="137" y="100.5">5</text><text class="br" x="100" y="70">MYDS</text>' +
          '<line class="hh" x1="100" y1="112" x2="100" y2="56"/><line class="mh" x1="100" y1="116" x2="100" y2="34"/><line class="sh" x1="100" y1="124" x2="100" y2="28"/><circle class="cd" cx="100" cy="100" r="4"/></svg></div>';
        return h;
      },
      update: function (el) {
        var d = new Date(), s = d.getSeconds(), m = d.getMinutes() + s / 60, hr = d.getHours() % 12 + m / 60;
        q(el, '.hh').setAttribute('transform', 'rotate(' + (hr * 30).toFixed(2) + ' 100 100)');
        q(el, '.mh').setAttribute('transform', 'rotate(' + (m * 6).toFixed(2) + ' 100 100)');
        q(el, '.sh').setAttribute('transform', 'rotate(' + (s * 6) + ' 100 100)');
        txt(el, '.dt', d.getDate());
      } },
    dclock: { name: 'Dijital saat', sub: 'saat, gün, tarih', ic: 'clock', r: 1.55, tick: true,
      html: function () { return '<div class="wgc wdc"><div class="wgh">Saat</div><div class="wt n">--:--</div><div class="ws"></div><div class="bar"><i></i></div></div>'; },
      update: function (el) {
        var d = new Date();
        txt(el, '.wt', ('0' + d.getHours()).slice(-2) + ':' + ('0' + d.getMinutes()).slice(-2));
        txt(el, '.ws', ['Pazar', 'Pazartesi', 'Salı', 'Çarşamba', 'Perşembe', 'Cuma', 'Cumartesi'][d.getDay()] + ' · ' + d.getDate() + ' ' + MONTHS[d.getMonth()]);
        q(el, '.bar i').style.width = (d.getSeconds() / 59 * 100).toFixed(1) + '%';
      } },
    weather: { name: 'Hava durumu', sub: 'şimdi ve 3 gün', ic: 'pcloud', r: 1.55,
      html: function () { return '<div class="wgc wwx"><div class="wgh">Hava</div><div class="pl"></div><div class="ic"></div><div class="wt n">—</div><div class="ds"></div><div class="dy"></div></div>'; },
      update: function (el, s) {
        var w = s.wx || {}, t = has(w.t) ? w.t : (has(s.temp) ? s.temp : null);
        txt(el, '.wt', t == null ? '—' : Math.round(t) + '°'); txt(el, '.pl', w.place || '');
        var k = wxKind(w.code, w.day), ic = q(el, '.ic'); if (ic._k !== k) { ic._k = k; ic.innerHTML = svg(k); }
        txt(el, '.ds', [wxText(w.code), has(w.feels) ? 'hissedilen ' + Math.round(w.feels) + '°' : '', has(w.wind) ? Math.round(w.wind) + ' km/s rüzgâr' : ''].filter(has).join(' · ') || 'Hava verisi bekleniyor (internet)');
        var D = w.days, sig = JSON.stringify(D || '');
        if (el._d !== sig) { el._d = sig; var h = '';
          if (D && D[0]) for (var i = 1; i < Math.min(4, D[0].length); i++) {
            var dt = new Date(D[0][i] + 'T12:00:00');
            h += '<div>' + svg(wxKind(D[1][i], true)) + '<b>' + DAYS[dt.getDay()] + '</b><span class="n">' + Math.round(D[2][i]) + '° / ' + Math.round(D[3][i]) + '°</span></div>'; }
          q(el, '.dy').innerHTML = h; }
      } },
    phone: { name: 'Telefon', sub: 'bağlantı, ara, Android Auto', ic: 'phone', r: 1.55,
      html: function () { return '<div class="wgc wph"><div class="wgh">Telefon</div><div class="ic">' + svg('phone') + '</div><div class="nm"></div><div class="st"></div><div class="bt"><button class="wgb on" data-o="phone">' + svg('phone') + 'Telefon</button><button class="wgb" data-o="aa">' + svg('aa') + 'Android Auto</button></div></div>'; },
      update: function (el, s) {
        var p = s.phone || {};
        txt(el, '.nm', p.name || (s.bt ? 'Bluetooth açık' : 'Telefon'));
        txt(el, '.st', p.on ? 'MyDS Telefon bağlı' + (p.via ? ' · ' + p.via : '') : s.bt ? 'Bluetooth ile eşleşmiş telefonla ara' : 'Bağlı telefon yok');
      } },
    eq: { name: 'Akıllı EQ', sub: 'aç / kapat, hazır ayarlar', ic: 'eq', r: 1.55,
      html: function () {
        return '<div class="wgc weq"><div class="wgh">Denon Hi-Fi</div><div class="lv"></div><div class="ic">' + svg('eq') + '</div><div class="nm">Akıllı EQ</div><div class="st"></div>' +
          '<button class="wgb tg" data-x="smart"></button><div class="bt">' + [['denon', 'Denon'], ['flat', 'Düz'], ['night', 'Gece'], ['road', 'Otoyol']].map(function (p) { return '<button class="wgb" data-p="' + p[0] + '">' + p[1] + '</button>'; }).join('') + '</div></div>';
      },
      update: function (el) {
        var now = Date.now(); if (el._at && now - el._at < 2500 && !el._force) return; el._at = now; el._force = false;
        var H = {}; try { H = JSON.parse(call('hifi') || '{}') || {}; } catch (e) { }
        el._smart = !!H.smart;
        var b = q(el, '[data-x=smart]'); b.classList.toggle('on', !!H.smart); b.textContent = H.smart ? 'Akıllı EQ açık' : 'Akıllı EQ kapalı';
        function d1(x) { x = Math.round((x || 0) * 10) / 10; return (x > 0 ? '+' : '') + String(x).replace('.', ','); }
        txt(el, '.st', H.smart ? (H.sErr || ('bas ' + d1((H.sLow || 0) + (H.sLoud || 0)) + ' · tiz ' + d1(H.sHigh) + ' · pay ' + d1(H.sHead) + ' dB')) : 'Hazır ayar: ' + ({ denon: 'Denon Hi-Fi', flat: 'Düz', night: 'Gece', road: 'Otoyol' }[H.preset] || H.preset || '—'));
        [].forEach.call(el.querySelectorAll('[data-p]'), function (x) { x.classList.toggle('on', x.dataset.p === H.preset); });
        var c = H.curve || [], lv = q(el, '.lv'), h = '';
        for (var i = 0; i < 10; i++) h += '<i style="height:' + Math.max(12, Math.min(100, 50 + (c[i] || 0) * 8)) + '%"></i>';
        if (lv._h !== h) { lv._h = h; lv.innerHTML = h; }
      },
      act: function (el, t) {
        if (t.dataset.x === 'smart') call('hifiSmart', !el._smart);
        else if (t.dataset.p) call('hifiPreset', t.dataset.p);
        el._force = true; return true;
      } },
    car: { name: 'Araç özeti', sub: 'menzil, yakıt, tüketim, motor', ic: 'car', r: 1.55, open: 'vehicle',
      html: function () { return '<div class="wgc wcr"><div class="wgh">Citroën DS4</div><div class="g"><div><span>Menzil</span><b class="n m1">—</b></div><div><span>Depoda</span><b class="n m2">—</b></div><div><span>Ortalama</span><b class="n m3">—</b></div><div><span>Motor</span><b class="n m4">—</b></div></div></div>'; },
      update: function (el, s) {
        function put(c, v, u) { var e = q(el, c), h = has(v) ? esc(v) + '<small>' + u + '</small>' : '—'; if (e._h !== h) { e._h = h; e.innerHTML = h; } }
        put('.m1', has(s.range) ? Math.round(s.range) : null, 'km');
        put('.m2', has(s.fuelLeft) ? Math.round(s.fuelLeft) : null, 'L');
        var a = s.avg100 > 0 ? s.avg100 : s.l100 > 0 ? s.l100 : s.per100; put('.m3', a > 0 ? Number(a).toFixed(1).replace('.', ',') : null, 'L/100');
        var cl = has(s.coolant) ? s.coolant : (s.obd && s.obd.v ? s.obd.v.cool : null); put('.m4', has(cl) ? Math.round(cl) : null, '°C');
      } },
    motor: { name: 'Motor sesi', sub: 'aç / kapat, ses seviyesi', ic: 'engine', r: 1,
      html: function () { return '<div class="wgc wmo"><div class="wgh">Motor sesi</div><button class="wgb big" data-x="on"></button><div class="wv n">—</div><div class="pm"><button class="wgb" data-x="-">−</button><button class="wgb" data-x="+">+</button></div></div>'; },
      update: function (el) {
        var now = Date.now(); if (el._at && now - el._at < 2500 && !el._force) return; el._at = now; el._force = false;
        var S = {}; try { S = JSON.parse(call('motorSettings') || '{}') || {}; } catch (e) { }
        el._S = S;
        var b = q(el, '[data-x=on]'); b.classList.toggle('on', !!S.on); b.innerHTML = svg('engine') + (S.on ? 'Açık' : 'Kapalı');
        var e = q(el, '.wv'), h = Math.round((S.volume == null ? 0.9 : S.volume) * 100) + '<small>%</small>'; if (e._h !== h) { e._h = h; e.innerHTML = h; }
      },
      act: function (el, t) {
        var S = el._S || {}, v = S.volume == null ? 0.9 : S.volume;
        if (t.dataset.x === 'on') call('motorSet', JSON.stringify({ on: !S.on }));
        else call('motorSet', JSON.stringify({ volume: Math.round(Math.max(0, Math.min(1.2, v + (t.dataset.x === '+' ? 0.1 : -0.1))) * 20) / 20 }));
        el._force = true; return true;
      } }
  };
  // ---- Vinyl Experience: a record turning at 33⅓ rpm (200°/s) with the cover as its label, a tone arm that
  // swings on at play and off at pause, and a soft run-down. The grooves are drawn ONCE to a picture; while
  // playing only that one layer is rotated (no filters or shadows on it). Lite mode: the record stands still.
  var VY = { list: [], raf: 0, last: 0, groove: '' };
  function grooves() {
    if (VY.groove) return VY.groove;
    var n = 512, cv = document.createElement('canvas'); cv.width = cv.height = n; var g = cv.getContext('2d'), c = n / 2;
    g.fillStyle = '#0c0c0e'; g.beginPath(); g.arc(c, c, c, 0, 7); g.fill();
    for (var r = c * 0.34; r < c * 0.985; r += 1.6) {           // fine grooves, a little uneven like a pressing
      g.strokeStyle = 'rgba(255,255,255,' + (0.025 + 0.035 * Math.abs(Math.sin(r * 0.37))) + ')';
      g.lineWidth = 0.8; g.beginPath(); g.arc(c, c, r, 0, 7); g.stroke();
    }
    [0.52, 0.68, 0.84].forEach(function (f) {                   // gaps between tracks
      g.strokeStyle = 'rgba(0,0,0,.9)'; g.lineWidth = 3; g.beginPath(); g.arc(c, c, c * f, 0, 7); g.stroke();
    });
    var sh = g.createConicGradient ? g.createConicGradient(0.6, c, c) : null;   // light caught by the grooves (turns with the record)
    if (sh) { [[0, .0], [.08, .10], [.16, 0], [.5, 0], [.58, .08], [.66, 0], [1, 0]].forEach(function (x) { sh.addColorStop(x[0], 'rgba(255,255,255,' + x[1] + ')'); });
      g.fillStyle = sh; g.beginPath(); g.arc(c, c, c * 0.985, 0, 7); g.arc(c, c, c * 0.34, 0, 7, true); g.fill(); }
    return (VY.groove = cv.toDataURL('image/png'));
  }
  function vySpin(t) {
    VY.raf = 0;
    var dt = VY.last ? Math.min(0.1, (t - VY.last) / 1000) : 0; VY.last = t;
    var lite = document.documentElement.classList.contains('lite'), busy = false;
    VY.list = VY.list.filter(function (d) { return d.el.isConnected; });
    VY.list.forEach(function (d) {
      var goal = d.playing && !lite ? 200 : 0;
      d.w += (goal - d.w) * Math.min(1, dt * (goal ? 1.6 : 1.1));   // spin up in ~1 s, run down softly
      if (Math.abs(d.w) < 0.5 && !goal) d.w = 0;
      d.a = (d.a + d.w * dt) % 360;
      d.rec.style.transform = 'rotate(' + d.a.toFixed(2) + 'deg)';
      if (d.w || goal) busy = true;
    });
    if (busy && !document.hidden) VY.raf = requestAnimationFrame(vySpin); else VY.last = 0;
  }
  function vyKick() { if (!VY.raf) { VY.last = 0; VY.raf = requestAnimationFrame(vySpin); } }
  document.addEventListener('visibilitychange', function () { if (!document.hidden) vyKick(); });
  /** Any element turned like a record while playing (spin up, 33⅓ rpm, soft run-down). */
  MW.spin = function (host, rec) {
    var d = VY.list.filter(function (x) { return x.host === host; })[0];
    if (!d) { d = { host: host, el: host, rec: rec || host, a: 0, w: 0, playing: false }; VY.list.push(d); }
    return { set: function (playing) { if (d.playing !== playing) { d.playing = playing; host.classList.toggle('on', playing); vyKick(); } } };
  };
  MW.vinyl = function (host) {   // turns any element holding .vy markup into a living record
    var g = q(host, '.vy-grv'); if (g && !g.style.backgroundImage) g.style.backgroundImage = 'url(' + grooves() + ')';
    return MW.spin(host, q(host, '.vy-rec'));
  };
  /** A theme's own record (any markup with .vy-grv for the grooves and .rec for the turning part). */
  MW.disc = function (host) {
    var g = q(host, '.vy-grv'); if (g && !g.style.backgroundImage) g.style.backgroundImage = 'url(' + grooves() + ')';
    return MW.spin(host, q(host, '.rec'));
  };
  MW.vinylHtml = function () {
    return '<div class="vy"><div class="vy-plate"></div><div class="vy-rec"><div class="vy-grv"></div><div class="vy-lbl"><div class="ph">' + svg('music') + '</div></div><i class="vy-pin"></i></div>' +
      '<div class="vy-sheen"></div>' +
      '<svg class="vy-arm" viewBox="0 0 100 100"><circle class="b" cx="84" cy="14" r="8"/><circle class="b2" cx="84" cy="14" r="3.2"/><path class="t" d="M84 14 L80 62 Q79 70 70 76"/><rect class="h" x="62" y="72" width="11" height="7" rx="1.5" transform="rotate(-34 67 75)"/></svg></div>';
  };
  K.vinyl = { name: 'Plak', sub: 'dönen plak, kapak, pikap kolu', ic: 'music', r: 1.55,
    html: function () {
      return '<div class="wgc wvy">' + MW.vinylHtml() + '<div class="tx"><div class="wgh" style="position:static">Plak</div><b></b><span></span>' +
        '<div class="bt"><button class="wgb" data-a="prev">' + svg('prev') + '</button><button class="wgb pp" data-a="play">' + svg('play') + '</button><button class="wgb" data-a="next">' + svg('next') + '</button></div></div></div>';
    },
    update: function (el, s) {
      txt(el, '.tx b', s.title || 'Çalan bir şey yok'); txt(el, '.tx span', s.artist || '');
      var pp = q(el, '.pp'), k = s.playing ? 'pause' : 'play'; if (pp._k !== k) { pp._k = k; pp.innerHTML = svg(k); }
      setArt(q(el, '.vy-lbl'), art(s));
      MW.vinyl(q(el, '.vy')).set(!!s.playing);
    } };
  K.vplayer = { name: 'Plak (kare)', sub: 'sadece dönen plak; dokun: çal / duraklat', ic: 'music', r: 1,
    html: function () { return '<div class="wvp" data-a="play">' + MW.vinylHtml() + '</div>'; },
    update: function (el, s) { setArt(q(el, '.vy-lbl'), art(s)); MW.vinyl(q(el, '.vy')).set(!!s.playing); } };
  // ---- Plak player: the cover as a turning disc with a spindle, half over a rounded card that holds the song,
  // a progress line and the keys. Colours come from the theme (card, text, accent).
  K.pplayer = { name: 'Plak player', sub: 'dönen kapak + şarkı kartı, ilerleme, düğmeler', ic: 'music', r: 1.55,
    html: function () {
      return '<div class="wpp"><div class="cd"><div class="tx"><b></b><span></span></div><div class="src"></div>' +
        '<div class="pg"><i></i></div><div class="tm"><span class="p n">0:00</span><span class="d n">0:00</span></div>' +
        '<div class="bt"><button data-a="prev">' + svg('prev') + '</button><button class="pp" data-a="play">' + svg('play') + '</button><button data-a="next">' + svg('next') + '</button></div></div>' +
        '<div class="dk" data-a="play"><div class="ph">' + svg('music') + '</div><i class="sp"></i></div></div>';
    },
    layout: function (el, w, h) {   // the disc is sized by the height; the card starts under its middle
      var d = Math.round(Math.min(h * 0.8, w * 0.42)), dk = q(el, '.dk'), cd = q(el, '.cd');
      dk.style.width = dk.style.height = d + 'px'; dk.style.top = Math.round((h - d) / 2) + 'px';
      cd.style.left = Math.round(d / 2) + 'px'; cd.style.paddingLeft = Math.round(d / 2 + h * 0.07) + 'px';
    },
    update: function (el, s) {
      txt(el, '.tx b', s.title || 'Çalan bir şey yok'); txt(el, '.tx span', s.artist || '');
      txt(el, '.src', s.srcLabel || ''); txt(el, '.tm .p', mmss(s.pos)); txt(el, '.tm .d', mmss(s.dur));
      q(el, '.pg i').style.width = (s.dur > 0 ? Math.min(100, (s.pos || 0) / s.dur * 100) : 0).toFixed(1) + '%';
      var pp = q(el, '.pp'), k = s.playing ? 'pause' : 'play'; if (pp._k !== k) { pp._k = k; pp.innerHTML = svg(k); }
      var dk = q(el, '.dk'); setArt(dk, art(s)); MW.spin(dk).set(!!s.playing);
    } };
  MW.KINDS = K;

  // ---- layout: a fixed grid of COLS columns across the widget area. A round/square widget takes 2
  // columns, a wide one 3. Each widget keeps its column, so the places stay where the driver put them.
  var COLS = 6;
  var row, key, list = [], last = {}, editing = false, sel = -1;
  function span(k) { return K[k] && K[k].r > 1.2 ? 3 : 2; }
  function save() { store(key, JSON.stringify(list)); }
  function gap() { return parseFloat(getComputedStyle(row).columnGap || getComputedStyle(row).gap) || 16; }
  function colW() { return (row.clientWidth + gap()) / COLS; }
  function occupied(skip) { var o = []; list.forEach(function (w, i) { if (i === skip) return; for (var c = w.c; c < w.c + span(w.k); c++) o[c] = true; }); return o; }
  function freeAt(c, s, skip) { if (c < 0 || c + s > COLS) return false; var o = occupied(skip); for (var x = c; x < c + s; x++) if (o[x]) return false; return true; }
  function firstFree(s) { for (var c = 0; c + s <= COLS; c++) if (freeAt(c, s, -1)) return c; return -1; }
  function normalize(raw) {
    var out = [], c = 0;
    (raw || []).forEach(function (w) {
      if (typeof w === 'string') w = { k: w, c: c };          // older saves: a plain list, left to right
      if (!w || !K[w.k]) return;
      var s = span(w.k), at = Math.max(0, Math.min(COLS - s, w.c | 0));
      list = out;
      if (!freeAt(at, s, -1)) at = firstFree(s);
      if (at < 0) return;
      out.push({ k: w.k, c: at }); c = at + s;
    });
    return out;
  }
  function place(el, w) {
    var cw = colW();
    el.style.left = Math.round(w.c * cw) + 'px';
    el.style.width = Math.round(span(w.k) * cw - gap()) + 'px';
  }

  function build() {
    row.innerHTML = '';
    var cw = colW();
    if (editing) {   // the empty places, drawn as dashed boxes the driver can tap to add a widget there
      for (var c = 0; c < COLS; c++) {
        var g = document.createElement('div'); g.className = 'wgslot' + (occupied(-1)[c] ? ' full' : ''); g.dataset.c = c;
        g.style.left = Math.round(c * cw) + 'px'; g.style.width = Math.round(cw - gap()) + 'px';
        g.innerHTML = '<b>+</b>';
        g.onclick = function (ev) { var c0 = +ev.currentTarget.dataset.c; if (sel >= 0) { moveTo(sel, c0); return; } picker(c0); };
        row.appendChild(g);
      }
    }
    list.forEach(function (w, i) {
      var d = K[w.k]; if (!d) return;
      var el = document.createElement('div'); el.className = 'wgi' + (editing && i === sel ? ' sel' : ''); el.dataset.k = w.k; el.dataset.i = i;
      place(el, w);
      el.innerHTML = d.html() + '<div class="wge"><button class="x" data-e="x">×</button></div>';
      el.onclick = function (ev) {
        var t = ev.target.closest('button,[data-a]');
        if (editing) {
          if (el._dragged) { el._dragged = false; return; }
          if (t && t.dataset.e === 'x') { list.splice(i, 1); sel = -1; save(); build(); return; }
          sel = sel === i ? -1 : i; build(); return;   // tap = pick it up; then tap an empty place
        }
        if (t && t.dataset.a) { call('media', t.dataset.a); return; }
        if (t && t.dataset.o) { call('open', t.dataset.o); return; }
        if (t && d.act && d.act(el, t)) { setTimeout(function () { d.update(el, last); }, 300); return; }
        if (d.open) call('open', d.open);
      };
      if (editing) drag(el, i);
      row.appendChild(el);
      if (d.layout) d.layout(el, parseFloat(el.style.width), row.clientHeight);
      try { d.update(el, last); } catch (e) { }
    });
    var hint = document.getElementById('wghint');
    if (hint) hint.textContent = sel >= 0 ? 'Şimdi boş bir yere dokun ya da sürükle' : 'Widget\'ı sürükle ya da dokunup boş yere dokun · boş yere dokun: ekle';
    if (window.sendRects) setTimeout(window.sendRects, 60);
  }

  /** Move widget i to start at column c (clamped). Widgets in the way move to the nearest free place;
   *  when one has nowhere to go, nothing moves. */
  function moveTo(i, c) {
    var w = list[i], s = span(w.k), keep = list.map(function (o) { return o.c; });
    w.c = Math.max(0, Math.min(COLS - s, c));
    var ok = true;
    list.forEach(function (o, n) {
      if (!ok || n === i || !(w.c < o.c + span(o.k) && o.c < w.c + s)) return;
      var best = -1, bd = 99, so = span(o.k);
      for (var x = 0; x + so <= COLS; x++) if (freeAt(x, so, n) && Math.abs(x - keep[n]) < bd) { bd = Math.abs(x - keep[n]); best = x; }
      if (best < 0) ok = false; else o.c = best;
    });
    if (!ok) list.forEach(function (o, n) { o.c = keep[n]; });
    sel = -1; save(); build();
  }

  function drag(el, i) {
    var x0, y0, on = false, base;
    el.addEventListener('pointerdown', function (e) {
      if (e.target.closest('button')) return;
      x0 = e.clientX; y0 = e.clientY; on = true; base = parseFloat(el.style.left);
      try { el.setPointerCapture(e.pointerId); } catch (x) { }
    });
    el.addEventListener('pointermove', function (e) {
      if (!on) return;
      var dx = e.clientX - x0;
      if (Math.abs(dx) > 10 || Math.abs(e.clientY - y0) > 10) { el._dragged = true; el.classList.add('drag'); }
      if (el._dragged) el.style.left = (base + dx) + 'px';
    });
    function end() {
      if (!on) return; on = false; el.classList.remove('drag');
      if (el._dragged) moveTo(i, Math.round(parseFloat(el.style.left) / colW()));
    }
    el.addEventListener('pointerup', end); el.addEventListener('pointercancel', end);
  }

  function picker(at) {
    var pk = document.getElementById('wgpk');
    function fitsK(k) { var s = span(k); return at !== undefined && freeAt(Math.min(at, COLS - s), s, -1) || firstFree(s) >= 0; }
    pk.innerHTML = '<div class="box"><h2>Widget ekle</h2><div class="ls">' + Object.keys(K).map(function (k) {
      var ok = fitsK(k);
      return '<button class="wgb" data-k="' + k + '"' + (ok ? '' : ' disabled') + '>' + svg(K[k].ic) + K[k].name + '<small>' + K[k].sub + ' · ' + (span(k) === 3 ? 'geniş' : 'kare') + (ok ? '' : ' · yer yok') + '</small></button>'; }).join('') +
      '</div><div class="ft"><button class="wgb" data-c="1">Vazgeç</button></div></div>';
    pk.classList.add('on');
    pk.onclick = function (ev) {
      var t = ev.target.closest('button');
      if (ev.target === pk || (t && t.dataset.c)) { pk.classList.remove('on'); return; }
      if (t && t.dataset.k && !t.disabled) {
        var s = span(t.dataset.k), c = at !== undefined ? Math.min(at, COLS - s) : -1;
        if (c < 0 || !freeAt(c, s, -1)) c = firstFree(s);
        if (c >= 0) { list.push({ k: t.dataset.k, c: c }); save(); }
        pk.classList.remove('on'); build();
      }
    };
  }
  function setEdit(on) {
    editing = on; sel = -1; row.classList.toggle('edit', on);
    document.body.classList.toggle('wgediting', on);
    document.getElementById('wgbar').classList.toggle('on', on);
    build();
  }

  MW.mount = function (el, storeKey, defaults) {
    row = el; key = storeKey;
    var raw; try { raw = JSON.parse(store(key) || 'null'); } catch (e) { raw = null; }
    list = normalize(Array.isArray(raw) ? raw : defaults.slice());
    var bar = document.createElement('div'); bar.id = 'wgbar';
    bar.innerHTML = '<div id="wghint"></div><button class="wgb" data-b="add">+ Widget ekle</button><button class="wgb" data-b="clr">Hepsini kaldır</button><button class="wgb on" data-b="ok">Bitti</button>';
    bar.onclick = function (ev) { var t = ev.target.closest('button'); if (!t) return; if (t.dataset.b === 'add') picker(); else if (t.dataset.b === 'clr') { list = []; sel = -1; save(); build(); } else setEdit(false); };
    document.body.appendChild(bar);
    var pk = document.createElement('div'); pk.id = 'wgpk'; document.body.appendChild(pk);
    // long press on the area (or on the empty place it covers) opens edit mode
    var timer = null, x0 = 0, y0 = 0;
    function down(e) { if (editing) return; x0 = e.clientX; y0 = e.clientY; clearTimeout(timer); timer = setTimeout(function () { timer = null; setEdit(true); }, 650); }
    function move(e) { if (timer && (Math.abs(e.clientX - x0) > 12 || Math.abs(e.clientY - y0) > 12)) { clearTimeout(timer); timer = null; } }
    function up() { clearTimeout(timer); timer = null; }
    row.addEventListener('pointerdown', down); addEventListener('pointermove', move); addEventListener('pointerup', up); addEventListener('pointercancel', up);
    MW.longPressFrom = function (target) { target.addEventListener('pointerdown', function (e) { if (e.target === target) down(e); }); };
    build();
    addEventListener('resize', build);
    setInterval(function () { [].forEach.call(row.querySelectorAll('.wgi'), function (el) { var d = K[el.dataset.k]; if (d && d.tick) try { d.update(el, last); } catch (e) { } }); }, 1000);
  };
  MW.update = function (s) {
    last = s || {};
    if (!row) return;
    [].forEach.call(row.querySelectorAll('.wgi'), function (el) { var d = K[el.dataset.k]; if (d && !d.tick) try { d.update(el, last); } catch (e) { } });
  };
  MW.edit = setEdit;
})();
