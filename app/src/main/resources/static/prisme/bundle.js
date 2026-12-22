/* Prisme: optional edge refraction for thin glass.
   Prisme.refract(root) bends the canvas along the rim of every .pz-refract element, like
   the edge of a real pane. Chromium only: other browsers keep the plain CSS blur. */
(function () {
  var n = 0, NS = 'http://www.w3.org/2000/svg', store;
  var ok = /Chrome\//.test(navigator.userAgent) && !(window.matchMedia && matchMedia('(prefers-reduced-transparency: reduce)').matches);

  /* Displacement map of a rounded rectangle: neutral grey inside, a push towards the
     centre inside the bezel, strongest at the very edge. */
  function map(w, h, r, bezel) {
    var c = document.createElement('canvas'); c.width = w; c.height = h;
    var g = c.getContext('2d'), d = g.createImageData(w, h), i = 0, hw = w / 2, hh = h / 2;
    r = Math.min(r, hw, hh);
    for (var y = 0; y < h; y++) for (var x = 0; x < w; x++, i += 4) {
      var px = x + .5 - hw, py = y + .5 - hh, qx = Math.abs(px) - hw + r, qy = Math.abs(py) - hh + r;
      var ox = Math.max(qx, 0), oy = Math.max(qy, 0), len = Math.hypot(ox, oy);
      var dist = r - len - Math.min(Math.max(qx, qy), 0), nx, ny;
      if (len > 0) { nx = ox / len; ny = oy / len; } else if (qx > qy) { nx = 1; ny = 0; } else { nx = 0; ny = 1; }
      var t = Math.max(0, 1 - dist / bezel), a = t * t * 127;
      d.data[i] = 128 - (px < 0 ? -nx : nx) * a; d.data[i + 1] = 128 - (py < 0 ? -ny : ny) * a; d.data[i + 2] = 128; d.data[i + 3] = 255;
    }
    g.putImageData(d, 0, 0); return c.toDataURL();
  }
  function el(name, attrs, parent) { var e = document.createElementNS(NS, name); for (var k in attrs) e.setAttribute(k, attrs[k]); parent.appendChild(e); return e; }

  function apply(host) {
    var w = Math.round(host.offsetWidth), h = Math.round(host.offsetHeight);
    if (!w || !h || w * h > 400000 || host._pz === w + 'x' + h) return;
    host._pz = w + 'x' + h;
    var id = host._pzId || (host._pzId = 'pz-refract-' + (++n)), old = document.getElementById(id);
    if (old) old.remove();
    if (!store) { store = el('svg', { width: 0, height: 0, 'aria-hidden': 'true', style: 'position:absolute' }, document.body); }
    var bezel = Math.min(18, h / 2.4), r = parseFloat(getComputedStyle(host).borderTopLeftRadius) || 0;
    var f = el('filter', { id: id, x: 0, y: 0, width: w, height: h, filterUnits: 'userSpaceOnUse', primitiveUnits: 'userSpaceOnUse', 'color-interpolation-filters': 'sRGB' }, store);
    el('feGaussianBlur', { 'in': 'SourceGraphic', stdDeviation: 7, result: 'b' }, f);
    el('feImage', { href: map(w, h, r, bezel), x: 0, y: 0, width: w, height: h, preserveAspectRatio: 'none', result: 'm' }, f);
    el('feDisplacementMap', { 'in': 'b', in2: 'm', scale: bezel * 3.2, xChannelSelector: 'R', yChannelSelector: 'G', result: 'd' }, f);
    el('feColorMatrix', { 'in': 'd', type: 'saturate', values: 1.7 }, f);
    host.style.setProperty('--pz-backdrop', 'url(#' + id + ')');
  }
  window.Prisme = {
    refract: function (root) {
      if (!ok) return;
      var ro = new ResizeObserver(function (es) { es.forEach(function (e) { apply(e.target); }); });
      (root || document).querySelectorAll('.pz-refract').forEach(function (h) { ro.observe(h); });
    }
  };
})();
