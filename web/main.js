// Boot the Mesin web terminal: build the terminal on the canvas, attach the
// simulated shell, and keep the grid fitted to its glass viewport.
(function () {
  'use strict';

  function boot() {
    var canvas = document.getElementById('screen');
    var host = document.getElementById('host');
    var meta = document.getElementById('meta');

    var term = new XenoTerminal(canvas, { fontSize: 15, lineHeight: 1.4 });
    term.fit();

    var shell = new MesinShell(term);
    shell.start();

    function refreshMeta() { meta.textContent = term.cols + '×' + term.rows; }
    refreshMeta();

    // Keep the grid fitted to the viewport (debounced to a frame).
    var pending = false;
    function onResize() {
      if (pending) return;
      pending = true;
      requestAnimationFrame(function () {
        pending = false;
        term.fit();
        refreshMeta();
      });
    }
    if (window.ResizeObserver) new ResizeObserver(onResize).observe(host);
    window.addEventListener('resize', onResize);

    // On-screen extra-keys bar (touch-friendly), with Termux-style one-shot
    // CTRL / ALT modifiers: tap a modifier, then a key, and it is folded into a
    // control byte (CTRL) or ESC-prefixed (ALT). The modifier clears after use.
    var keysEl = document.getElementById('keys');
    var mods = { ctrl: false, alt: false };

    function syncMods() {
      var btns = keysEl.querySelectorAll('button[data-mod]');
      for (var i = 0; i < btns.length; i++) {
        var name = btns[i].getAttribute('data-mod');
        var on = mods[name];
        btns[i].setAttribute('aria-pressed', on ? 'true' : 'false');
        btns[i].classList.toggle('on', on);
      }
    }

    function applyMods(seq) {
      // CTRL only meaningfully combines with a single printable character.
      if (mods.ctrl && seq.length === 1) {
        var code = seq.toUpperCase().charCodeAt(0);
        if (code >= 64 && code <= 95) seq = String.fromCharCode(code - 64);
        else if (code >= 97 && code <= 122) seq = String.fromCharCode(code - 96);
      }
      if (mods.alt) seq = '\x1b' + seq;
      mods.ctrl = false; mods.alt = false; syncMods();
      return seq;
    }

    keysEl.addEventListener('click', function (e) {
      var btn = e.target.closest('button');
      if (!btn) return;
      var mod = btn.getAttribute('data-mod');
      if (mod) { mods[mod] = !mods[mod]; syncMods(); term.focus(); return; }

      var act = btn.getAttribute('data-act');
      if (act === 'clear') { mods.ctrl = mods.alt = false; syncMods(); term.send('\x0c'); }
      else if (act === 'pgup') term.scrollLines(term.rows - 1);
      else if (act === 'pgdn') term.scrollLines(-(term.rows - 1));
      else if (btn.hasAttribute('data-seq')) term.send(applyMods(btn.getAttribute('data-seq')));
      term.focus();
    });

    // Focus the terminal to start typing immediately.
    term.focus();
    window.addEventListener('focus', function () { term.focus(); });
  }

  // Wait for the monospace web font so cell metrics are correct on first paint.
  function start() {
    if (document.fonts && document.fonts.ready) {
      var done = false;
      var go = function () { if (done) return; done = true; boot(); };
      document.fonts.ready.then(go);
      setTimeout(go, 1200); // fallback if the font never resolves
    } else {
      boot();
    }
  }

  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start);
  else start();
})();
