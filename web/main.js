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

    // On-screen extra-keys bar (touch-friendly).
    document.getElementById('keys').addEventListener('click', function (e) {
      var btn = e.target.closest('button');
      if (!btn) return;
      var act = btn.getAttribute('data-act');
      if (act === 'clear') term.send('\x0c');
      else if (act === 'pgup') term.scrollLines(term.rows - 1);
      else if (act === 'pgdn') term.scrollLines(-(term.rows - 1));
      else if (btn.hasAttribute('data-seq')) term.send(btn.getAttribute('data-seq'));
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

  // Install the offline app shell so Mesin runs with no network.
  if ('serviceWorker' in navigator) {
    window.addEventListener('load', function () {
      navigator.serviceWorker.register('sw.js').catch(function () {});
    });
  }
})();
