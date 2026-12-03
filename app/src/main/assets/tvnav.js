/*
 * TV remote navigation for the embedded web player.
 *
 * The page's own controls are plain <button>s with no keyboard support, so the
 * Activity forwards remote keys here as __tvnav.key(name). We move a visible
 * highlight between visible buttons by screen position (spatial navigation) and
 * click the highlighted one on OK. Safe to inject more than once.
 */
(function () {
  if (window.__tvnav) return;

  var FOCUS_CLASS = '__tvnav-focus';
  var style = document.createElement('style');
  style.textContent =
    '.' + FOCUS_CLASS + '{' +
    'outline:4px solid #4da3ff !important;' +
    'outline-offset:4px !important;' +
    'border-radius:14px !important;' +
    'background-color:rgba(77,163,255,0.28) !important;' +
    'box-shadow:0 0 18px 4px rgba(77,163,255,0.65) !important;' +
    '}';
  (document.head || document.documentElement).appendChild(style);

  var current = null;

  function video() { return document.querySelector('video'); }

  // Effective opacity including ancestors (the player fades its control bar out).
  function opacity(el) {
    var o = 1;
    for (var e = el; e && e !== document.documentElement; e = e.parentElement) {
      var cs = getComputedStyle(e);
      if (cs.display === 'none' || cs.visibility === 'hidden') return 0;
      o *= parseFloat(cs.opacity || '1');
    }
    return o;
  }

  function candidates() {
    var out = [];
    var nodes = document.querySelectorAll('button, [role="button"]');
    for (var i = 0; i < nodes.length; i++) {
      var el = nodes[i];
      if (el.disabled) continue;
      var r = el.getBoundingClientRect();
      if (r.width < 12 || r.height < 12) continue;
      if (r.right < 0 || r.bottom < 0 || r.left > innerWidth || r.top > innerHeight) continue;
      if (opacity(el) < 0.05) continue;
      out.push(el);
    }
    return out;
  }

  function center(el) {
    var r = el.getBoundingClientRect();
    return { x: r.left + r.width / 2, y: r.top + r.height / 2, area: r.width * r.height };
  }

  // Default target: the biggest button near the middle of the screen (play/pause).
  function pickDefault(list) {
    var best = null, bestScore = Infinity;
    list.forEach(function (el) {
      var c = center(el);
      var d = Math.hypot(c.x - innerWidth / 2, c.y - innerHeight / 2);
      var score = d - Math.sqrt(c.area) * 2;
      if (score < bestScore) { bestScore = score; best = el; }
    });
    return best;
  }

  function setFocus(el) {
    if (current && current !== el) current.classList.remove(FOCUS_CLASS);
    current = el;
    if (el) el.classList.add(FOCUS_CLASS);
  }

  // Simulate pointer activity so the player shows its auto-hidden controls.
  function wakeControls() {
    var x = innerWidth / 2, y = innerHeight / 2;
    var target = document.elementFromPoint(x, y) || document.body;
    ['pointermove', 'mousemove'].forEach(function (type) {
      try {
        var Ev = type === 'pointermove' && window.PointerEvent ? PointerEvent : MouseEvent;
        target.dispatchEvent(new Ev(type, { bubbles: true, clientX: x, clientY: y }));
      } catch (e) {}
    });
  }

  function move(dir) {
    var list = candidates();
    if (!list.length) return;
    if (!current || list.indexOf(current) < 0) { setFocus(pickDefault(list)); return; }
    var from = center(current), best = null, bestScore = Infinity;
    list.forEach(function (el) {
      if (el === current) return;
      var c = center(el), dx = c.x - from.x, dy = c.y - from.y, main, cross;
      if (dir === 'left') { main = -dx; cross = Math.abs(dy); }
      else if (dir === 'right') { main = dx; cross = Math.abs(dy); }
      else if (dir === 'up') { main = -dy; cross = Math.abs(dx); }
      else { main = dy; cross = Math.abs(dx); }
      if (main <= 4) return; // not in that direction
      var score = main + cross * 2.5;
      if (score < bestScore) { bestScore = score; best = el; }
    });
    if (best) setFocus(best);
  }

  function togglePlay() {
    var v = video();
    if (!v) return;
    if (v.paused) { var p = v.play(); if (p && p.catch) p.catch(function () {}); }
    else v.pause();
  }

  function seek(delta) {
    var v = video();
    if (v && isFinite(v.duration)) v.currentTime = Math.max(0, Math.min(v.duration, v.currentTime + delta));
  }

  window.__tvnav = {
    key: function (name) {
      wakeControls();
      switch (name) {
        case 'left': case 'right': case 'up': case 'down':
          // Controls may be faded out; give them a moment to appear before measuring.
          (function attempt(tries) {
            if (candidates().length || tries <= 0) move(name);
            else setTimeout(function () { attempt(tries - 1); }, 100);
          })(5);
          break;
        case 'enter':
          if (current && candidates().indexOf(current) >= 0) current.click();
          else {
            var list = candidates();
            if (list.length) setFocus(pickDefault(list)); else togglePlay();
          }
          break;
        case 'playpause': togglePlay(); break;
        case 'play': { var v = video(); if (v && v.paused) togglePlay(); break; }
        case 'pause': { var w = video(); if (w && !w.paused) w.pause(); break; }
        case 'ffwd': seek(10); break;
        case 'rewind': seek(-10); break;
      }
    }
  };

  // Once the movie is ready, pre-highlight Play so a single OK starts it.
  var readyTimer = setInterval(function () {
    var v = video();
    if (v && v.readyState >= 1) {
      clearInterval(readyTimer);
      wakeControls();
      requestAnimationFrame(function () {
        var list = candidates();
        if (!current && list.length) setFocus(pickDefault(list));
      });
    }
  }, 500);
  setTimeout(function () { clearInterval(readyTimer); }, 120000);
})();
