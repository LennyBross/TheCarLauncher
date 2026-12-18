/* Moruk's voice wave: glowing spectral strands that rise in the middle of a light line.
   MorukWave.attach(canvas) → {set({state, level})}; state: idle | listening | hearing | thinking | speaking.
   The colours follow the theme's accent (CSS --a); "spectral" spreads them round the colour wheel.
   Drawn with plain 2D canvas, additive light; stops drawing when the page is hidden. */
(function () {
  function hueOf(css) {
    var m = /#([0-9a-f]{6})/i.exec(css || ''), r, g, b;
    if (m) { var n = parseInt(m[1], 16); r = (n >> 16) / 255; g = (n >> 8 & 255) / 255; b = (n & 255) / 255; }
    else { m = /(\d+)[ ,]+(\d+)[ ,]+(\d+)/.exec(css || ''); if (!m) return 210; r = m[1] / 255; g = m[2] / 255; b = m[3] / 255; }
    var mx = Math.max(r, g, b), mn = Math.min(r, g, b), d = mx - mn, h = 0;
    if (!d) return 210;
    if (mx === r) h = ((g - b) / d) % 6; else if (mx === g) h = (b - r) / d + 2; else h = (r - g) / d + 4;
    return (h * 60 + 360) % 360;
  }

  function attach(cv, opt) {
    opt = opt || {};
    var cx = cv.getContext('2d'), W = 0, H = 0, dpr = Math.min(2, window.devicePixelRatio || 1);
    var st = { state: 'idle', level: 0 }, amp = 0.08, lev = 0, t0 = performance.now(), raf = 0, hue = 210, spread = opt.spread || 150;
    function size() { var r = cv.getBoundingClientRect(); W = Math.max(1, r.width); H = Math.max(1, r.height); cv.width = W * dpr; cv.height = H * dpr; }
    function theme() { try { hue = hueOf(getComputedStyle(document.body).getPropertyValue('--a')); } catch (e) { } }
    size(); theme();
    window.addEventListener('resize', size);

    function frame(now) {
      raf = requestAnimationFrame(frame);
      if (document.hidden) return;
      var t = (now - t0) / 1000, s = st.state;
      // how tall the wave wants to be in this state
      var speak = s === 'speaking' ? 0.55 + 0.35 * Math.abs(Math.sin(t * 7.3) * Math.sin(t * 2.1 + 1)) : 0;
      lev += ((st.level || 0) / 100 - lev) * 0.25;
      var want = s === 'speaking' ? speak : s === 'hearing' || s === 'listening' ? 0.12 + lev * 0.9 : s === 'thinking' ? 0.22 + 0.08 * Math.sin(t * 3) : 0.07 + 0.03 * Math.sin(t * 1.3);
      amp += (want - amp) * 0.12;

      cx.setTransform(dpr, 0, 0, dpr, 0, 0);
      cx.globalCompositeOperation = 'source-over';
      cx.fillStyle = 'rgba(0,0,0,0.35)';           // a little trail, like the long exposure in the picture
      cx.fillRect(0, 0, W, H);
      cx.globalCompositeOperation = 'lighter';
      var mid = H / 2, A = H * 0.42 * amp, N = 9, speed = s === 'thinking' ? 2.6 : s === 'speaking' ? 4.2 : 1.6;

      // the light line the wave rises from
      var g = cx.createLinearGradient(0, 0, W, 0);
      g.addColorStop(0, 'hsla(' + hue + ',100%,60%,0)');
      g.addColorStop(0.5, 'hsla(' + hue + ',100%,80%,0.9)');
      g.addColorStop(1, 'hsla(' + (hue + 30) + ',100%,60%,0)');
      cx.strokeStyle = g; cx.lineWidth = 2; cx.shadowBlur = 18; cx.shadowColor = 'hsla(' + hue + ',100%,60%,0.9)';
      cx.beginPath(); cx.moveTo(0, mid); cx.lineTo(W, mid); cx.stroke();

      for (var k = 0; k < N; k++) {
        var f = k / (N - 1), h = (hue - spread / 2 + spread * f + 360) % 360;
        var ph = t * speed + k * 0.35, fq = 2.2 + 0.25 * Math.sin(k * 1.7);
        cx.strokeStyle = 'hsla(' + h + ',100%,' + (62 + 10 * Math.sin(t + k)) + '%,0.55)';
        cx.shadowColor = 'hsla(' + h + ',100%,55%,1)';
        cx.shadowBlur = 14; cx.lineWidth = 1.6 + (k % 3 === 0 ? 1 : 0);
        cx.beginPath();
        for (var x = 0; x <= W; x += 3) {
          var u = (x / W - 0.5) * 2;                          // -1..1 across the screen
          var env = Math.exp(-u * u * 4.5);                   // only the middle rises
          var y = mid + A * env * Math.sin(u * fq * Math.PI + ph) * (0.6 + 0.4 * Math.cos(k * 0.9 + t * 0.7));
          if (x === 0) cx.moveTo(x, y); else cx.lineTo(x, y);
        }
        cx.stroke();
      }
      // a soft bloom in the centre
      var rg = cx.createRadialGradient(W / 2, mid, 0, W / 2, mid, Math.max(40, A * 1.8));
      rg.addColorStop(0, 'hsla(' + (hue + spread * 0.25) + ',100%,60%,' + (0.10 + amp * 0.25) + ')');
      rg.addColorStop(1, 'hsla(' + hue + ',100%,50%,0)');
      cx.shadowBlur = 0; cx.fillStyle = rg; cx.fillRect(0, 0, W, H);
    }
    raf = requestAnimationFrame(frame);
    return {
      set: function (o) { if (o.state) st.state = o.state; if (o.level != null) st.level = o.level; },
      theme: theme,
      stop: function () { cancelAnimationFrame(raf); window.removeEventListener('resize', size); }
    };
  }
  window.MorukWave = { attach: attach };
})();
