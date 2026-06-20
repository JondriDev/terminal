// MesinShell — a self-contained simulated shell that drives XenoTerminal.
//
// There is no kernel and no PTY here (a browser can't fork/exec) — instead this
// stands in for the program on the other end of the terminal: it does its own
// line editing, history and tab-completion over the ANSI stream, then runs
// built-in commands against an in-memory filesystem. Same I/O contract as the
// real Mesin, demo-shaped.
(function (global) {
  'use strict';

  // XENO-themed SGR shortcuts (indexed colours map to the Deep Field palette).
  var R = '\x1b[0m', B = '\x1b[1m';
  var SIG = '\x1b[36m', AUR = '\x1b[32m', ION = '\x1b[34m', PLA = '\x1b[35m',
      AMB = '\x1b[33m', DAN = '\x1b[31m', DIM = '\x1b[90m', XEN = '\x1b[97m';

  var LINKS = {
    'design-system': 'https://jondridev.github.io/design-system/',
    'aplikasi-ai': 'https://jondridev.github.io/the-empire/',
    'aplikasi': 'https://jondridev.github.io/the-empire/',
    'mesin': 'https://jondridev.github.io/terminal/',
    'terminal': 'https://jondridev.github.io/terminal/',
    'empire': 'https://jondridev.github.io/the-empire/',
    'the-empire': 'https://jondridev.github.io/the-empire/',
    'hub': 'https://jondridev.github.io/JondriDev/',
    'core': 'https://jondridev.github.io/JondriDev/',
    'github': 'https://github.com/JondriDev'
  };

  function dir(children) { return { type: 'dir', children: children || {} }; }
  function file(content) { return { type: 'file', content: content }; }

  function buildFs() {
    return dir({
      home: dir({
        jondridev: dir({
          'README.md': file(
            '# JondriDev\n\nOne account. One mesh. One design language — XENO.\n' +
            'An ecosystem of mobile-first apps, now all on the web.\n'),
          '.xenorc': file('THEME=deep-field\nLANG=en,id\nMOTION=on\n'),
          ecosystem: dir({
            'design-system': dir({ 'index.html': file('<!-- XENO showcase -->') }),
            'aplikasi-ai': dir({ 'pubspec.yaml': file('name: aplikasi_ai_indonesia') }),
            'mesin': dir({ 'mesin.c': file('/* PTY: fork/exec/ioctl */') }),
            'cakra': dir({ 'agent.dart': file('// in-app AI agent') })
          }),
          notes: dir({
            '2026-goal.txt': file('Deploy the full ecosystem. Get hired remotely.\n')
          })
        })
      }),
      etc: dir({ motd: file('Welcome to the XENO mesh.') }),
      usr: dir({ bin: dir({}) })
    });
  }

  function MesinShell(term) {
    this.term = term;
    this.fs = buildFs();
    this.cwd = ['home', 'jondridev'];
    this.buf = '';
    this.pos = 0;
    this.history = [];
    this.histIndex = -1;
    this.stash = '';

    var self = this;
    term.onData = function (d) { self.feed(d); };

    this.commands = this._buildCommands();
  }

  // ── Output helpers ─────────────────────────────────────────────────────
  MesinShell.prototype.print = function (s) { this.term.write(String(s).replace(/\n/g, '\r\n')); };
  MesinShell.prototype.println = function (s) { this.print((s == null ? '' : s) + '\n'); };

  MesinShell.prototype.prompt = function () {
    var path = this._displayCwd();
    return '\r' + SIG + B + '◎ mesin' + R + DIM + ':' + R + ION + path + R + AUR + ' ❯ ' + R;
  };

  MesinShell.prototype.start = function () {
    this._banner();
    this.term.write(this.prompt());
  };

  // ── Line editor ────────────────────────────────────────────────────────
  MesinShell.prototype._redraw = function () {
    // Rewrite the current line: CR, clear, prompt+buf, then reposition cursor.
    this.term.write('\r\x1b[K' + this.prompt() + this.buf);
    var back = this.buf.length - this.pos;
    if (back > 0) this.term.write('\x1b[' + back + 'D');
  };

  MesinShell.prototype.feed = function (data) {
    // Multi-char control tokens first.
    if (data === '\r' || data === '\n') return this._submit();
    if (data === '\x7f' || data === '\b') return this._backspace();
    if (data === '\t') return this._complete();
    if (data === '\x1b[A') return this._history(-1);
    if (data === '\x1b[B') return this._history(1);
    if (data === '\x1b[C') { if (this.pos < this.buf.length) { this.pos++; this._redraw(); } return; }
    if (data === '\x1b[D') { if (this.pos > 0) { this.pos--; this._redraw(); } return; }
    if (data === '\x1b[H' || data === '\x01') { this.pos = 0; this._redraw(); return; }   // Home / C-a
    if (data === '\x1b[F' || data === '\x05') { this.pos = this.buf.length; this._redraw(); return; } // End / C-e
    if (data === '\x1b[3~') return this._delete();
    if (data === '\x03') { this.print('^C'); this.buf = ''; this.pos = 0; this.histIndex = -1; this.print('\n'); this.term.write(this.prompt()); return; } // C-c
    if (data === '\x0c') { this.term.clear(); this.term.write(this.prompt() + this.buf); this._reposition(); return; } // C-l
    if (data === '\x15') { this.buf = this.buf.slice(this.pos); this.pos = 0; this._redraw(); return; } // C-u
    if (data === '\x0b') { this.buf = this.buf.slice(0, this.pos); this._redraw(); return; } // C-k
    if (data === '\x17') return this._killWord(); // C-w
    if (data === '\x04') { if (!this.buf) { this.println(''); this.println(DIM + 'logout — (this is a demo; refresh to reboot)' + R); this.term.write(this.prompt()); } return; } // C-d
    if (data.charCodeAt(0) === 0x1b) return; // swallow other escapes

    // Printable text (single key or pasted run).
    var clean = '';
    for (var i = 0; i < data.length; i++) {
      var code = data.charCodeAt(i);
      if (code >= 0x20 && code !== 0x7f) clean += data[i];
    }
    if (clean) { this._insert(clean); }
  };

  MesinShell.prototype._reposition = function () {
    var back = this.buf.length - this.pos;
    if (back > 0) this.term.write('\x1b[' + back + 'D');
  };
  MesinShell.prototype._insert = function (s) {
    this.buf = this.buf.slice(0, this.pos) + s + this.buf.slice(this.pos);
    this.pos += s.length; this._redraw();
  };
  MesinShell.prototype._backspace = function () {
    if (this.pos === 0) return;
    this.buf = this.buf.slice(0, this.pos - 1) + this.buf.slice(this.pos);
    this.pos--; this._redraw();
  };
  MesinShell.prototype._delete = function () {
    if (this.pos >= this.buf.length) return;
    this.buf = this.buf.slice(0, this.pos) + this.buf.slice(this.pos + 1);
    this._redraw();
  };
  MesinShell.prototype._killWord = function () {
    var left = this.buf.slice(0, this.pos).replace(/\s*\S+\s*$/, '');
    this.buf = left + this.buf.slice(this.pos);
    this.pos = left.length; this._redraw();
  };
  MesinShell.prototype._history = function (dir) {
    if (this.history.length === 0) return;
    if (this.histIndex === -1) { this.stash = this.buf; this.histIndex = this.history.length; }
    this.histIndex += dir;
    if (this.histIndex < 0) this.histIndex = 0;
    if (this.histIndex >= this.history.length) { this.histIndex = -1; this.buf = this.stash; }
    else this.buf = this.history[this.histIndex];
    this.pos = this.buf.length; this._redraw();
  };

  MesinShell.prototype._submit = function () {
    this.term.write('\r\n');
    var line = this.buf.trim();
    this.buf = ''; this.pos = 0; this.histIndex = -1;
    if (line) {
      if (this.history[this.history.length - 1] !== line) this.history.push(line);
      this._run(line);
    }
    this.term.write(this.prompt());
  };

  // ── Tab completion ─────────────────────────────────────────────────────
  MesinShell.prototype._complete = function () {
    var left = this.buf.slice(0, this.pos);
    var tokens = left.split(/\s+/);
    var isCmd = tokens.length <= 1;
    var frag = tokens[tokens.length - 1];
    var candidates;

    if (isCmd) {
      candidates = Object.keys(this.commands).filter(function (c) { return c.indexOf(frag) === 0; });
    } else {
      var node = this._resolve(this._dirname(frag));
      var base = this._basename(frag);
      candidates = (node && node.type === 'dir')
        ? Object.keys(node.children).filter(function (n) { return n.indexOf(base) === 0; })
        : [];
      frag = base;
    }
    if (candidates.length === 0) return;
    if (candidates.length === 1) {
      var add = candidates[0].slice(frag.length);
      var node2 = isCmd ? null : this._resolve(this._joinFrag(tokens[tokens.length - 1], add));
      this._insert(add + (node2 && node2.type === 'dir' ? '/' : ' '));
      return;
    }
    // Multiple: print the list and redraw the prompt line.
    this.term.write('\r\n');
    this.println(candidates.map(function (c) { return SIG + c + R; }).join('   '));
    this.term.write(this.prompt() + this.buf);
    this._reposition();
  };

  MesinShell.prototype._joinFrag = function (frag, add) {
    var full = frag + add;
    return full;
  };
  MesinShell.prototype._dirname = function (p) {
    var i = p.lastIndexOf('/');
    return i < 0 ? '.' : p.slice(0, i) || '/';
  };
  MesinShell.prototype._basename = function (p) {
    var i = p.lastIndexOf('/');
    return i < 0 ? p : p.slice(i + 1);
  };

  // ── Filesystem ─────────────────────────────────────────────────────────
  MesinShell.prototype._displayCwd = function () {
    var p = '/' + this.cwd.join('/');
    if (p.indexOf('/home/jondridev') === 0) p = '~' + p.slice('/home/jondridev'.length);
    return p || '/';
  };
  MesinShell.prototype._resolvePath = function (arg) {
    var parts;
    if (!arg || arg === '') parts = this.cwd.slice();
    else if (arg === '~' || arg.indexOf('~/') === 0) parts = ('home/jondridev/' + arg.slice(2)).split('/');
    else if (arg.charAt(0) === '/') parts = arg.split('/');
    else parts = this.cwd.concat(arg.split('/'));
    var out = [];
    for (var i = 0; i < parts.length; i++) {
      var seg = parts[i];
      if (seg === '' || seg === '.') continue;
      if (seg === '..') out.pop();
      else out.push(seg);
    }
    return out;
  };
  MesinShell.prototype._resolve = function (arg) {
    var parts = this._resolvePath(arg);
    var node = this.fs;
    for (var i = 0; i < parts.length; i++) {
      if (node.type !== 'dir' || !node.children[parts[i]]) return null;
      node = node.children[parts[i]];
    }
    return node;
  };

  // ── Commands ───────────────────────────────────────────────────────────
  MesinShell.prototype._run = function (line) {
    var argv = line.match(/(?:[^\s"]+|"[^"]*")+/g).map(function (a) { return a.replace(/"/g, ''); });
    var cmd = argv[0];
    var fn = this.commands[cmd];
    if (!fn) { this.println(DAN + 'mesin: command not found: ' + R + cmd + DIM + '  (try `help`)' + R); return; }
    try { fn.call(this, argv.slice(1)); }
    catch (e) { this.println(DAN + 'error: ' + R + (e && e.message ? e.message : e)); }
  };

  MesinShell.prototype._buildCommands = function () {
    var cmds = {};

    cmds.help = function () {
      this.println('');
      this.println(B + SIG + '  Mesin' + R + DIM + ' — XENO terminal · built-in commands' + R);
      this.println('');
      var rows = [
        ['help', 'this list'], ['about', 'about Mesin & the ecosystem'],
        ['neofetch', 'system readout'], ['ls / cd / pwd', 'navigate the mesh'],
        ['cat <file>', 'print a file'], ['tree [path]', 'recursive listing'],
        ['mkdir / touch / rm', 'mutate the in-memory fs'], ['echo <text>', 'print text'],
        ['colors', 'ANSI palette test'], ['date / uname / whoami', 'environment'],
        ['history', 'command history'], ['open <node>', 'open an app in a new tab'],
        ['clear', 'clear the screen'], ['banner', 'reprint the welcome']
      ];
      for (var i = 0; i < rows.length; i++) {
        this.println('  ' + AUR + this._pad(rows[i][0], 22) + R + DIM + rows[i][1] + R);
      }
      this.println('');
      this.println(DIM + '  keys: ↑/↓ history · Tab complete · Ctrl-L clear · Ctrl-C cancel · wheel/PgUp scroll' + R);
      this.println('');
    };

    cmds.about = function () {
      this.println('');
      this.println(B + 'Mesin' + R + DIM + ' ("machine") — a terminal built from first principles.' + R);
      this.println('On Android it is native ' + SIG + 'Kotlin + C' + R + ', spawning a real shell through a');
      this.println('pseudo-terminal (PTY) and parsing VT100/ANSI by hand. A browser sandbox');
      this.println('can\'t fork a PTY — so this ' + ION + 'web build' + R + ' reuses the same renderer + ANSI');
      this.println('model and runs a simulated shell instead. One design language, everywhere.');
      this.println('');
      this.println(DIM + 'Part of the JondriDev XENO mesh — `open hub` to see the constellation.' + R);
      this.println('');
    };

    cmds.neofetch = function () {
      var p = global.XENO_PALETTE;
      var art = [
        SIG + '        ╭───────╮        ' + R,
        SIG + '      ╭─┘  ' + XEN + '◎' + SIG + '   └─╮      ' + R,
        SIG + '     │   ' + DIM + 'signal' + SIG + '   │     ' + R,
        SIG + '      ╰─┐      ┌─╯      ' + R,
        SIG + '        ╰───────╯        ' + R
      ];
      var info = [
        B + 'jondri' + R + DIM + '@' + R + B + 'mesin' + R,
        DIM + '─────────────────' + R,
        AUR + 'os' + R + '      XENO Deep Field',
        AUR + 'host' + R + '    JondriDev mesh',
        AUR + 'shell' + R + '   mesin-sh 1.0 (web)',
        AUR + 'theme' + R + '   Holographic Glass',
        AUR + 'palette' + R + ' 256-colour + truecolor',
        AUR + 'uptime' + R + '  ' + this._uptime()
      ];
      this.println('');
      for (var i = 0; i < Math.max(art.length, info.length); i++) {
        this.println('  ' + (art[i] || this._pad('', 24)) + '  ' + (info[i] || ''));
      }
      // Palette swatches.
      var sw = '   ';
      for (var c = 0; c < 8; c++) sw += '\x1b[4' + c + 'm  ' + R;
      sw += '  ';
      for (var c2 = 0; c2 < 8; c2++) sw += '\x1b[10' + c2 + 'm  ' + R;
      this.println(sw);
      this.println('');
    };

    cmds.ls = function (args) {
      var flags = args.filter(function (a) { return a.charAt(0) === '-'; }).join('');
      var paths = args.filter(function (a) { return a.charAt(0) !== '-'; });
      var target = paths[0] || '.';
      var node = this._resolve(target);
      if (!node) return this.println(DAN + 'ls: no such path: ' + R + target);
      if (node.type === 'file') return this.println(target);
      var names = Object.keys(node.children).sort();
      if (flags.indexOf('a') < 0) names = names.filter(function (n) { return n.charAt(0) !== '.'; });
      if (names.length === 0) return;
      var self = this;
      var styled = names.map(function (n) {
        var c = node.children[n];
        return c.type === 'dir' ? ION + B + n + '/' + R : (n.charAt(0) === '.' ? DIM + n + R : n);
      });
      if (flags.indexOf('l') >= 0) {
        styled.forEach(function (s, i) {
          var c = node.children[names[i]];
          var meta = c.type === 'dir' ? 'drwxr-xr-x' : '-rw-r--r--';
          self.println(DIM + meta + '  ' + R + s);
        });
      } else {
        this.println(this._columns(styled, names));
      }
    };

    cmds.cd = function (args) {
      var t = args[0] || '~';
      var node = this._resolve(t);
      if (!node) return this.println(DAN + 'cd: no such directory: ' + R + t);
      if (node.type !== 'dir') return this.println(DAN + 'cd: not a directory: ' + R + t);
      this.cwd = this._resolvePath(t);
    };

    cmds.pwd = function () { this.println('/' + this.cwd.join('/')); };

    cmds.cat = function (args) {
      if (!args[0]) return this.println(DIM + 'usage: cat <file>' + R);
      for (var i = 0; i < args.length; i++) {
        var node = this._resolve(args[i]);
        if (!node) this.println(DAN + 'cat: no such file: ' + R + args[i]);
        else if (node.type === 'dir') this.println(DAN + 'cat: is a directory: ' + R + args[i]);
        else this.print(node.content);
      }
    };

    cmds.tree = function (args) {
      var root = this._resolve(args[0] || '.');
      if (!root || root.type !== 'dir') return this.println(DAN + 'tree: not a directory' + R);
      this.println(ION + (args[0] || '.') + R);
      var self = this;
      (function walk(node, prefix) {
        var keys = Object.keys(node.children).sort();
        keys.forEach(function (k, i) {
          var last = i === keys.length - 1;
          var child = node.children[k];
          var branch = last ? '└── ' : '├── ';
          self.println(DIM + prefix + branch + R + (child.type === 'dir' ? ION + k + '/' + R : k));
          if (child.type === 'dir') walk(child, prefix + (last ? '    ' : '│   '));
        });
      })(root, '');
    };

    cmds.mkdir = function (args) {
      if (!args[0]) return this.println(DIM + 'usage: mkdir <name>' + R);
      var parent = this._resolve('.');
      parent.children[args[0]] = dir({});
    };
    cmds.touch = function (args) {
      if (!args[0]) return this.println(DIM + 'usage: touch <name>' + R);
      var parent = this._resolve('.');
      if (!parent.children[args[0]]) parent.children[args[0]] = file('');
    };
    cmds.rm = function (args) {
      var t = args.filter(function (a) { return a.charAt(0) !== '-'; })[0];
      if (!t) return this.println(DIM + 'usage: rm [-r] <name>' + R);
      var name = this._basename(t);
      var parent = this._resolve(this._dirname(t));
      if (parent && parent.children[name]) delete parent.children[name];
      else this.println(DAN + 'rm: no such file: ' + R + t);
    };

    cmds.echo = function (args) { this.println(args.join(' ')); };
    cmds.whoami = function () { this.println('jondri'); };
    cmds.uname = function (args) {
      this.println(args.indexOf('-a') >= 0
        ? 'Mesin XENO 1.0 web deep-field x86_64 GNU/Browser'
        : 'Mesin');
    };
    cmds.date = function () { this.println(new Date().toString()); };
    cmds.history = function () {
      var self = this;
      this.history.forEach(function (h, i) { self.println(DIM + self._pad(' ' + (i + 1), 5) + R + '  ' + h); });
    };
    cmds.clear = function () { this.term.clear(); };
    cmds.banner = function () { this._banner(); };

    cmds.colors = function () {
      this.println('');
      this.println(DIM + '  standard / bright:' + R);
      var line = '  ';
      for (var i = 0; i < 8; i++) line += '\x1b[3' + i + 'm██' + R;
      line += '  ';
      for (var j = 0; j < 8; j++) line += '\x1b[9' + j + 'm██' + R;
      this.println(line);
      this.println('  ' + B + SIG + 'signal' + R + ' ' + AUR + 'aurora' + R + ' ' + ION + 'ion' + R + ' ' +
        PLA + 'plasma' + R + ' ' + AMB + 'amber' + R + ' ' + DAN + 'ember' + R);
      this.println('');
    };

    cmds.open = function (args) {
      var key = (args[0] || '').toLowerCase();
      var url = LINKS[key];
      if (!url) {
        this.println(DIM + 'open: unknown node. try: ' + R +
          Object.keys(LINKS).map(function (k) { return SIG + k + R; }).join(', '));
        return;
      }
      this.println(DIM + 'opening ' + R + ION + url + R + DIM + ' …' + R);
      try { global.open(url, '_blank', 'noopener'); } catch (e) {}
    };

    cmds.exit = function () { this.println(DIM + 'There is no exit from the mesh. (refresh to reboot)' + R); };
    cmds.man = function (a) { this.println(DIM + 'man: no manuals — try `help` or `about`.' + R); };

    return cmds;
  };

  // ── Misc helpers ───────────────────────────────────────────────────────
  MesinShell.prototype._pad = function (s, n) {
    s = String(s); while (s.length < n) s += ' '; return s;
  };
  MesinShell.prototype._columns = function (styled) {
    return '  ' + styled.join('   ');
  };
  MesinShell.prototype._uptime = function () {
    var s = Math.floor((Date.now() - (this._boot || (this._boot = Date.now()))) / 1000);
    return s + 's';
  };

  MesinShell.prototype._banner = function () {
    this._boot = this._boot || Date.now();
    var L = [
      '',
      SIG + '   ███╗   ███╗ ███████╗ ███████╗ ██╗ ███╗   ██╗' + R,
      SIG + '   ████╗ ████║ ██╔════╝ ██╔════╝ ██║ ████╗  ██║' + R,
      SIG + '   ██╔████╔██║ █████╗   ███████╗ ██║ ██╔██╗ ██║' + R,
      ION + '   ██║╚██╔╝██║ ██╔══╝   ╚════██║ ██║ ██║╚██╗██║' + R,
      ION + '   ██║ ╚═╝ ██║ ███████╗ ███████║ ██║ ██║ ╚████║' + R,
      DIM + '   ╚═╝     ╚═╝ ╚══════╝ ╚══════╝ ╚═╝ ╚═╝  ╚═══╝' + R,
      '',
      '   ' + DIM + 'XENO terminal' + R + DIM + ' · web demo · ' + R + AUR + 'one account · one mesh' + R,
      '   ' + DIM + 'type ' + R + B + AUR + 'help' + R + DIM + ' to begin · ' + R + B + ION + 'neofetch' + R +
        DIM + ' for a readout · ' + R + B + PLA + 'open hub' + R + DIM + ' for the ecosystem' + R,
      ''
    ];
    for (var i = 0; i < L.length; i++) this.println(L[i]);
  };

  global.MesinShell = MesinShell;
})(window);
