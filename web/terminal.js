// XenoTerminal — a compact VT100/ANSI terminal for the browser.
//
// This is the web counterpart of Mesin's native stack: a cell grid driven by an
// ANSI state machine (cf. TerminalEmulator.kt) painted by a run-grouping canvas
// renderer with an alpha block cursor (cf. TerminalRenderer.kt). It is display +
// input only — a "program" (the simulated shell) drives it via `write()` and
// receives keystrokes through `onData`, exactly like the real PTY model, minus
// the kernel.
(function (global) {
  'use strict';

  var PAL = global.XENO_PALETTE;

  // Attribute bit flags.
  var BOLD = 1, DIM = 2, ITALIC = 4, UNDERLINE = 8, INVERSE = 16, STRIKE = 32;

  function blankCell() { return { ch: ' ', fg: null, bg: null, attr: 0 }; }
  function blankRow(cols) {
    var r = new Array(cols);
    for (var i = 0; i < cols; i++) r[i] = blankCell();
    return r;
  }

  function dimHex(h) {
    var r = (parseInt(h.slice(1, 3), 16) * 2 / 3) | 0;
    var g = (parseInt(h.slice(3, 5), 16) * 2 / 3) | 0;
    var b = (parseInt(h.slice(5, 7), 16) * 2 / 3) | 0;
    return '#' + [r, g, b].map(function (v) { return ('0' + v.toString(16)).slice(-2); }).join('');
  }

  function XenoTerminal(canvas, opts) {
    opts = opts || {};
    this.canvas = canvas;
    this.ctx = canvas.getContext('2d', { alpha: false });
    this.fontFamily = opts.fontFamily || "'JetBrains Mono', ui-monospace, monospace";
    this.fontSize = opts.fontSize || 15;
    this.lineHeight = opts.lineHeight || 1.4;
    this.scrollbackMax = opts.scrollbackMax || 2000;

    this.cols = 80; this.rows = 24;
    this.screen = []; this.scrollback = [];
    this.cx = 0; this.cy = 0; this.savedCx = 0; this.savedCy = 0;
    this.curFg = null; this.curBg = null; this.curAttr = 0;
    this.cursorVisible = true; this.blinkOn = true;
    this.scrollOffset = 0;
    this.onData = null;

    // Parser state.
    this._state = 'text';
    this._params = '';

    this._measure();
    this._initGrid(this.cols, this.rows);
    this._bindInput();

    var self = this;
    this._blink = setInterval(function () {
      self.blinkOn = !self.blinkOn;
      self.render();
    }, 530);
  }

  XenoTerminal.prototype._measure = function () {
    var ctx = this.ctx;
    ctx.font = this.fontSize + "px " + this.fontFamily;
    this.cellW = ctx.measureText('M').width || this.fontSize * 0.6;
    this.cellH = Math.round(this.fontSize * this.lineHeight);
  };

  XenoTerminal.prototype._initGrid = function (cols, rows) {
    this.cols = cols; this.rows = rows;
    this.screen = [];
    for (var y = 0; y < rows; y++) this.screen.push(blankRow(cols));
    this.cx = Math.min(this.cx, cols - 1);
    this.cy = Math.min(this.cy, rows - 1);
  };

  // ── Sizing ─────────────────────────────────────────────────────────────
  XenoTerminal.prototype.fit = function () {
    var rect = this.canvas.parentNode.getBoundingClientRect();
    var dpr = global.devicePixelRatio || 1;
    var cssW = Math.max(1, Math.floor(rect.width));
    var cssH = Math.max(1, Math.floor(rect.height));
    var cols = Math.max(20, Math.floor(cssW / this.cellW));
    var rows = Math.max(6, Math.floor(cssH / this.cellH));

    this.canvas.width = Math.floor(cols * this.cellW * dpr);
    this.canvas.height = Math.floor(rows * this.cellH * dpr);
    this.canvas.style.width = Math.floor(cols * this.cellW) + 'px';
    this.canvas.style.height = Math.floor(rows * this.cellH) + 'px';
    this.ctx.setTransform(dpr, 0, 0, dpr, 0, 0);

    if (cols !== this.cols || rows !== this.rows) this._reflow(cols, rows);
    this.render();
  };

  XenoTerminal.prototype._reflow = function (cols, rows) {
    // Simple reflow: keep content top-aligned, clamp cursor, re-pad rows.
    var old = this.screen, oldRows = this.rows;
    this._initGrid(cols, rows);
    for (var y = 0; y < Math.min(rows, oldRows); y++) {
      for (var x = 0; x < Math.min(cols, old[y].length); x++) this.screen[y][x] = old[y][x];
    }
    this.cy = Math.min(this.cy, rows - 1);
    this.cx = Math.min(this.cx, cols - 1);
  };

  // ── Writing / parsing ──────────────────────────────────────────────────
  XenoTerminal.prototype.write = function (str) {
    this.scrollOffset = 0; // snap to bottom on output
    for (var i = 0; i < str.length; i++) this._consume(str[i], str.charCodeAt(i));
    this.render();
  };

  XenoTerminal.prototype._consume = function (ch, code) {
    if (this._state === 'esc') {
      if (ch === '[') { this._state = 'csi'; this._params = ''; }
      else if (ch === '7') { this.savedCx = this.cx; this.savedCy = this.cy; this._state = 'text'; }
      else if (ch === '8') { this.cx = this.savedCx; this.cy = this.savedCy; this._state = 'text'; }
      else if (ch === 'M') { this._reverseIndex(); this._state = 'text'; }
      else this._state = 'text';
      return;
    }
    if (this._state === 'csi') {
      if ((code >= 0x30 && code <= 0x3f)) { this._params += ch; return; } // params / private
      this._dispatchCsi(ch);
      this._state = 'text';
      return;
    }
    // text state
    switch (code) {
      case 0x1b: this._state = 'esc'; return;           // ESC
      case 0x0a: case 0x0b: case 0x0c: this._lineFeed(); return; // LF / VT / FF
      case 0x0d: this.cx = 0; return;                   // CR
      case 0x09:                                        // TAB
        this.cx = Math.min(this.cols - 1, (Math.floor(this.cx / 8) + 1) * 8); return;
      case 0x08: this.cx = Math.max(0, this.cx - 1); return; // BS
      case 0x07: return;                                // BELL
      default:
        if (code < 0x20) return;
        this._putChar(ch);
    }
  };

  XenoTerminal.prototype._putChar = function (ch) {
    if (this.cx >= this.cols) { this.cx = 0; this._lineFeed(); }
    this.screen[this.cy][this.cx] = { ch: ch, fg: this.curFg, bg: this.curBg, attr: this.curAttr };
    this.cx++;
  };

  XenoTerminal.prototype._lineFeed = function () {
    this.cy++;
    if (this.cy >= this.rows) { this._scrollUp(); this.cy = this.rows - 1; }
  };

  XenoTerminal.prototype._reverseIndex = function () {
    this.cy--;
    if (this.cy < 0) { this.cy = 0; this.screen.unshift(blankRow(this.cols)); this.screen.pop(); }
  };

  XenoTerminal.prototype._scrollUp = function () {
    this.scrollback.push(this.screen.shift());
    if (this.scrollback.length > this.scrollbackMax) this.scrollback.shift();
    this.screen.push(blankRow(this.cols));
  };

  XenoTerminal.prototype._dispatchCsi = function (final) {
    var priv = this._params.charAt(0) === '?';
    var raw = priv ? this._params.slice(1) : this._params;
    var parts = raw.split(';').map(function (s) { return s === '' ? 0 : parseInt(s, 10); });
    var n = parts[0] || 0;

    switch (final) {
      case 'm': this._sgr(raw === '' ? [0] : parts); break;
      case 'H': case 'f':
        this.cy = Math.min(this.rows - 1, Math.max(0, (parts[0] || 1) - 1));
        this.cx = Math.min(this.cols - 1, Math.max(0, (parts[1] || 1) - 1)); break;
      case 'A': this.cy = Math.max(0, this.cy - (n || 1)); break;
      case 'B': this.cy = Math.min(this.rows - 1, this.cy + (n || 1)); break;
      case 'C': this.cx = Math.min(this.cols - 1, this.cx + (n || 1)); break;
      case 'D': this.cx = Math.max(0, this.cx - (n || 1)); break;
      case 'G': this.cx = Math.min(this.cols - 1, Math.max(0, (n || 1) - 1)); break;
      case 'd': this.cy = Math.min(this.rows - 1, Math.max(0, (n || 1) - 1)); break;
      case 'J': this._eraseDisplay(n); break;
      case 'K': this._eraseLine(n); break;
      case 's': this.savedCx = this.cx; this.savedCy = this.cy; break;
      case 'u': this.cx = this.savedCx; this.cy = this.savedCy; break;
      case 'h': if (priv && n === 25) this.cursorVisible = true; break;
      case 'l': if (priv && n === 25) this.cursorVisible = false; break;
      default: break; // unsupported sequences are silently ignored
    }
  };

  XenoTerminal.prototype._sgr = function (params) {
    for (var i = 0; i < params.length; i++) {
      var c = params[i];
      if (c === 0) { this.curFg = null; this.curBg = null; this.curAttr = 0; }
      else if (c === 1) this.curAttr |= BOLD;
      else if (c === 2) this.curAttr |= DIM;
      else if (c === 3) this.curAttr |= ITALIC;
      else if (c === 4) this.curAttr |= UNDERLINE;
      else if (c === 7) this.curAttr |= INVERSE;
      else if (c === 9) this.curAttr |= STRIKE;
      else if (c === 22) this.curAttr &= ~(BOLD | DIM);
      else if (c === 23) this.curAttr &= ~ITALIC;
      else if (c === 24) this.curAttr &= ~UNDERLINE;
      else if (c === 27) this.curAttr &= ~INVERSE;
      else if (c === 29) this.curAttr &= ~STRIKE;
      else if (c >= 30 && c <= 37) this.curFg = PAL.colors[c - 30];
      else if (c === 39) this.curFg = null;
      else if (c >= 40 && c <= 47) this.curBg = PAL.colors[c - 40];
      else if (c === 49) this.curBg = null;
      else if (c >= 90 && c <= 97) this.curFg = PAL.colors[c - 90 + 8];
      else if (c >= 100 && c <= 107) this.curBg = PAL.colors[c - 100 + 8];
      else if (c === 38 || c === 48) {
        var target = c === 38 ? 'curFg' : 'curBg';
        if (params[i + 1] === 5) { this[target] = PAL.colors[params[i + 2] & 255]; i += 2; }
        else if (params[i + 1] === 2) {
          var r = params[i + 2] | 0, g = params[i + 3] | 0, b = params[i + 4] | 0;
          this[target] = '#' + [r, g, b].map(function (v) { return ('0' + (v & 255).toString(16)).slice(-2); }).join('');
          i += 4;
        }
      }
    }
  };

  XenoTerminal.prototype._eraseLine = function (mode) {
    var row = this.screen[this.cy];
    var from = 0, to = this.cols;
    if (mode === 0) from = this.cx;
    else if (mode === 1) to = this.cx + 1;
    for (var x = from; x < to; x++) row[x] = blankCell();
  };

  XenoTerminal.prototype._eraseDisplay = function (mode) {
    if (mode === 2) { for (var y = 0; y < this.rows; y++) this.screen[y] = blankRow(this.cols); return; }
    if (mode === 0) { this._eraseLine(0); for (var y2 = this.cy + 1; y2 < this.rows; y2++) this.screen[y2] = blankRow(this.cols); }
    else if (mode === 1) { this._eraseLine(1); for (var y3 = 0; y3 < this.cy; y3++) this.screen[y3] = blankRow(this.cols); }
  };

  XenoTerminal.prototype.clear = function () {
    this.scrollback = [];
    for (var y = 0; y < this.rows; y++) this.screen[y] = blankRow(this.cols);
    this.cx = 0; this.cy = 0; this.scrollOffset = 0;
    this.render();
  };

  // ── Rendering (run-grouped, alpha block cursor) ──────────────────────────
  XenoTerminal.prototype._visibleRows = function () {
    if (this.scrollOffset <= 0) return this.screen;
    var view = this.scrollback.concat(this.screen);
    var start = this.scrollback.length - this.scrollOffset;
    return view.slice(start, start + this.rows);
  };

  XenoTerminal.prototype._resolve = function (cell) {
    var fg = cell.fg || PAL.fg, bg = cell.bg || PAL.bg;
    if (cell.attr & INVERSE) { var t = fg; fg = bg; bg = t; }
    if (cell.attr & DIM) fg = dimHex(fg);
    return { fg: fg, bg: bg };
  };

  XenoTerminal.prototype.render = function () {
    var ctx = this.ctx, cw = this.cellW, chh = this.cellH;
    var rows = this._visibleRows();

    ctx.fillStyle = PAL.bg;
    ctx.fillRect(0, 0, this.cols * cw, this.rows * chh);
    ctx.textBaseline = 'middle';
    ctx.textAlign = 'left';

    for (var y = 0; y < this.rows; y++) {
      var row = rows[y]; if (!row) continue;
      var x = 0;
      while (x < this.cols) {
        var cell = row[x] || blankCell();
        var col = this._resolve(cell);
        var attr = cell.attr;
        // Extend the run while style matches.
        var end = x + 1;
        while (end < this.cols) {
          var c2 = row[end] || blankCell();
          if (c2.fg !== cell.fg || c2.bg !== cell.bg || c2.attr !== cell.attr) break;
          end++;
        }
        var px = x * cw, pw = (end - x) * cw, py = y * chh;
        if (col.bg !== PAL.bg) { ctx.fillStyle = col.bg; ctx.fillRect(px, py, pw, chh); }

        // Build the run text.
        var s = '';
        for (var k = x; k < end; k++) s += (row[k] && row[k].ch) || ' ';
        if (s.trim() !== '') {
          var weight = (attr & BOLD) ? '700 ' : '400 ';
          var style = (attr & ITALIC) ? 'italic ' : '';
          ctx.font = style + weight + this.fontSize + "px " + this.fontFamily;
          ctx.fillStyle = col.fg;
          ctx.fillText(s, px, py + chh / 2 + 0.5);
          if (attr & UNDERLINE) { ctx.fillRect(px, py + chh - 2, pw, 1); }
          if (attr & STRIKE) { ctx.fillRect(px, py + chh / 2, pw, 1); }
        }
        x = end;
      }
    }

    // Cursor — only at the live bottom, drawn as an alpha block (cf. renderer).
    if (this.scrollOffset <= 0 && this.cursorVisible && this.blinkOn) {
      ctx.globalAlpha = 0.63;
      ctx.fillStyle = PAL.cursor;
      ctx.fillRect(this.cx * cw, this.cy * chh, cw, chh);
      ctx.globalAlpha = 1;
    }
  };

  // ── Input ────────────────────────────────────────────────────────────────
  XenoTerminal.prototype.scrollLines = function (delta) {
    var max = this.scrollback.length;
    this.scrollOffset = Math.max(0, Math.min(max, this.scrollOffset + delta));
    this.render();
  };

  XenoTerminal.prototype.focus = function () { if (this.inputEl) this.inputEl.focus(); };

  // Public: inject input as if typed (used by the on-screen extra-keys bar).
  XenoTerminal.prototype.send = function (data) { this._emit(data); };

  XenoTerminal.prototype._emit = function (data) {
    this.scrollOffset = 0;
    if (this.onData) this.onData(data);
  };

  XenoTerminal.prototype._bindInput = function () {
    var self = this;
    var host = this.canvas.parentNode;

    // A transparent textarea overlay captures keystrokes. Hardware keys are
    // handled in `keydown` with preventDefault (so the textarea stays empty);
    // mobile soft-keyboards / IMEs that skip keydown are caught by `input`.
    // font-size:16px avoids iOS focus-zoom; it is visually invisible.
    var ta = document.createElement('textarea');
    ta.className = 'xeno-input';
    ta.setAttribute('autocomplete', 'off');
    ta.setAttribute('autocorrect', 'off');
    ta.setAttribute('autocapitalize', 'off');
    ta.setAttribute('spellcheck', 'false');
    ta.setAttribute('aria-label', 'Mesin terminal input');
    host.appendChild(ta);
    this.inputEl = ta;

    ta.addEventListener('keydown', function (e) {
      if (e.isComposing) return;
      var k = e.key;

      // Alt+<char> → ESC-prefixed byte (Meta), the standard terminal convention.
      if (e.altKey && !e.ctrlKey && !e.metaKey) {
        if (k.length === 1) { e.preventDefault(); self._emit('\x1b' + k); }
        return;
      }

      if (e.ctrlKey && !e.metaKey) {
        // Let Ctrl+V fall through to the browser so the native paste fires
        // (Ctrl+V is the paste shortcut on Windows/Linux; Cmd+V on macOS is
        // already excluded above). Other Ctrl-combos emit control bytes.
        if (k === 'v' || k === 'V') return;
        if (k.length === 1 && /[a-z]/i.test(k)) {
          e.preventDefault();
          self._emit(String.fromCharCode(k.toUpperCase().charCodeAt(0) - 64)); // Ctrl-A => 1
        }
        return;
      }

      switch (k) {
        case 'Enter': e.preventDefault(); self._emit('\r'); return;
        case 'Backspace': e.preventDefault(); self._emit('\x7f'); return;
        case 'Tab': e.preventDefault(); self._emit('\t'); return;
        case 'Escape': e.preventDefault(); self._emit('\x1b'); return;
        case 'ArrowUp': e.preventDefault(); self._emit('\x1b[A'); return;
        case 'ArrowDown': e.preventDefault(); self._emit('\x1b[B'); return;
        case 'ArrowRight': e.preventDefault(); self._emit('\x1b[C'); return;
        case 'ArrowLeft': e.preventDefault(); self._emit('\x1b[D'); return;
        case 'Home': e.preventDefault(); self._emit('\x1b[H'); return;
        case 'End': e.preventDefault(); self._emit('\x1b[F'); return;
        case 'Delete': e.preventDefault(); self._emit('\x1b[3~'); return;
        case 'PageUp': e.preventDefault(); self.scrollLines(self.rows - 1); return;
        case 'PageDown': e.preventDefault(); self.scrollLines(-(self.rows - 1)); return;
        default:
          if (k.length === 1 && !e.metaKey) { e.preventDefault(); self._emit(k); }
      }
    });

    ta.addEventListener('input', function () {
      var v = ta.value;
      if (!v) return;
      ta.value = '';
      var out = '';
      for (var i = 0; i < v.length; i++) {
        var code = v.charCodeAt(i);
        if (v[i] === '\n' || v[i] === '\r') { if (out) { self._emit(out); out = ''; } self._emit('\r'); }
        else if (code >= 0x20 && code !== 0x7f) out += v[i];
      }
      if (out) self._emit(out);
    });

    ta.addEventListener('paste', function (e) {
      e.preventDefault();
      var text = (e.clipboardData || global.clipboardData).getData('text');
      ta.value = '';
      if (!text) return;
      // Emit printable runs separated by carriage returns, the same way the
      // `input` listener does, so a multi-line paste submits line-by-line
      // instead of collapsing into a single command.
      text = text.replace(/\r\n/g, '\r').replace(/\n/g, '\r');
      var out = '';
      for (var i = 0; i < text.length; i++) {
        var code = text.charCodeAt(i);
        if (text[i] === '\r') { if (out) { self._emit(out); out = ''; } self._emit('\r'); }
        else if (code >= 0x20 && code !== 0x7f) out += text[i];
      }
      if (out) self._emit(out);
    });

    host.addEventListener('wheel', function (e) {
      if (self.scrollback.length === 0) return;
      e.preventDefault();
      self.scrollLines(e.deltaY < 0 ? 3 : -3);
    }, { passive: false });

    host.addEventListener('mousedown', function () { setTimeout(function () { ta.focus(); }, 0); });
  };

  global.XenoTerminal = XenoTerminal;
})(window);
