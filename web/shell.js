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
    'aplikasi-ai': 'https://jondridev.github.io/aplikasi-ai-indonesia/',
    'aplikasi': 'https://jondridev.github.io/aplikasi-ai-indonesia/',
    'mesin': 'https://jondridev.github.io/mesin/',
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
    this.env = {
      USER: 'jondri', HOME: '/home/jondridev', SHELL: '/usr/bin/mesin-sh',
      TERM: 'xterm-256color', LANG: 'en_US.UTF-8', PATH: '/usr/bin:/bin',
      THEME: 'deep-field', MESH: 'xeno'
    };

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
        ['neofetch', 'system readout'], ['ls [-la] / cd / pwd', 'navigate the mesh'],
        ['cat / head / tail', 'read files'], ['tree [path]', 'recursive listing'],
        ['grep / wc / find', 'search & count'], ['mkdir / touch / rm', 'mutate the fs'],
        ['cp / mv', 'copy / move nodes'], ['echo / printf', 'print text'],
        ['env / export / which', 'environment'], ['date / uptime / whoami', 'system'],
        ['uname [-a] / hostname', 'identity'], ['seq / expr', 'numbers'],
        ['colors', 'ANSI palette test'], ['history', 'command history'],
        ['open <node>', 'open an app in a new tab'], ['clear', 'clear the screen'],
        ['banner', 'reprint the welcome']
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
        this.println(DIM + 'total ' + names.length + R);
        styled.forEach(function (s, i) {
          var c = node.children[names[i]];
          var meta = c.type === 'dir' ? 'drwxr-xr-x' : '-rw-r--r--';
          var size = c.type === 'dir' ? 4096 : (c.content ? c.content.length : 0);
          self.println(DIM + meta + ' jondri xeno ' + self._padL(String(size), 6) + ' Jun 18 ' + R + s);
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

    cmds.cp = function (args) {
      var paths = args.filter(function (a) { return a.charAt(0) !== '-'; });
      if (paths.length < 2) return this.println(DIM + 'usage: cp <src> <dst>' + R);
      var src = this._resolve(paths[0]);
      if (!src) return this.println(DAN + 'cp: no such file: ' + R + paths[0]);
      var clone = JSON.parse(JSON.stringify(src));
      var dstName = this._basename(paths[1]);
      var dstParent = this._resolve(this._dirname(paths[1]));
      if (!dstParent || dstParent.type !== 'dir') return this.println(DAN + 'cp: no such directory: ' + R + paths[1]);
      dstParent.children[dstName] = clone;
    };
    cmds.mv = function (args) {
      var paths = args.filter(function (a) { return a.charAt(0) !== '-'; });
      if (paths.length < 2) return this.println(DIM + 'usage: mv <src> <dst>' + R);
      var srcName = this._basename(paths[0]);
      var srcParent = this._resolve(this._dirname(paths[0]));
      if (!srcParent || !srcParent.children[srcName]) return this.println(DAN + 'mv: no such file: ' + R + paths[0]);
      var node = srcParent.children[srcName];
      var dstName = this._basename(paths[1]);
      var dstParent = this._resolve(this._dirname(paths[1]));
      if (!dstParent || dstParent.type !== 'dir') return this.println(DAN + 'mv: no such directory: ' + R + paths[1]);
      dstParent.children[dstName] = node;
      delete srcParent.children[srcName];
    };

    cmds.head = function (args) { this._headTail(args, true); };
    cmds.tail = function (args) { this._headTail(args, false); };

    cmds.wc = function (args) {
      var paths = args.filter(function (a) { return a.charAt(0) !== '-'; });
      var flags = args.filter(function (a) { return a.charAt(0) === '-'; }).join('');
      if (!paths[0]) return this.println(DIM + 'usage: wc [-lwc] <file>' + R);
      var node = this._resolve(paths[0]);
      if (!node || node.type !== 'file') return this.println(DAN + 'wc: no such file: ' + R + paths[0]);
      var text = node.content;
      var lines = text.length ? text.replace(/\n$/, '').split('\n').length : 0;
      var words = text.split(/\s+/).filter(Boolean).length;
      var bytes = text.length;
      var only = flags.replace(/-/g, '');
      var self = this;
      var out = [];
      if (!only || only.indexOf('l') >= 0) out.push(lines);
      if (!only || only.indexOf('w') >= 0) out.push(words);
      if (!only || only.indexOf('c') >= 0) out.push(bytes);
      this.println(out.map(function (n) { return self._pad(String(n), 7); }).join('') + ' ' + paths[0]);
    };

    cmds.grep = function (args) {
      var flags = args.filter(function (a) { return a.charAt(0) === '-'; }).join('');
      var rest = args.filter(function (a) { return a.charAt(0) !== '-'; });
      var pat = rest[0];
      if (pat == null) return this.println(DIM + 'usage: grep [-in] <pattern> <file>' + R);
      var ci = flags.indexOf('i') >= 0, num = flags.indexOf('n') >= 0;
      var re;
      try { re = new RegExp(pat, ci ? 'i' : ''); }
      catch (e) { return this.println(DAN + 'grep: bad pattern' + R); }
      var node = this._resolve(rest[1]);
      if (!node || node.type !== 'file') return this.println(DAN + 'grep: no such file: ' + R + (rest[1] || ''));
      var self = this;
      node.content.replace(/\n$/, '').split('\n').forEach(function (ln, i) {
        if (re.test(ln)) {
          var hl = ln.replace(re, function (m) { return AMB + m + R; });
          self.println((num ? DIM + (i + 1) + ':' + R : '') + hl);
        }
      });
    };

    cmds.find = function (args) {
      var start = args.filter(function (a) { return a.charAt(0) !== '-'; })[0] || '.';
      var nameIdx = args.indexOf('-name');
      var pat = nameIdx >= 0 ? args[nameIdx + 1] : null;
      var rx = pat ? new RegExp('^' + pat.replace(/[.+^${}()|[\]\\]/g, '\\$&').replace(/\*/g, '.*').replace(/\?/g, '.') + '$') : null;
      var root = this._resolve(start);
      if (!root) return this.println(DAN + 'find: no such path: ' + R + start);
      var self = this;
      (function walk(node, path) {
        if (!rx || rx.test(self._basename(path) || path)) {
          self.println(node.type === 'dir' ? ION + path + R : path);
        }
        if (node.type === 'dir') {
          Object.keys(node.children).sort().forEach(function (k) {
            walk(node.children[k], (path === '.' ? '' : path === '/' ? '' : path) + '/' + k);
          });
        }
      })(root, start);
    };

    cmds.sleep = function (args) { /* no real delay in a single-threaded demo */ };

    cmds.echo = function (args) {
      // Support -n (suppress the trailing newline); $VARS are expanded.
      var noNl = args[0] === '-n';
      if (noNl) args = args.slice(1);
      var self = this;
      var out = args.map(function (a) { return self._expand(a); });
      if (noNl) this.print(out.join(' '));
      else this.println(out.join(' '));
    };
    cmds.printf = function (args) {
      if (!args.length) return;
      var fmt = this._expand(args[0]);
      var rest = args.slice(1);
      var k = 0;
      var out = fmt
        .replace(/\\n/g, '\n').replace(/\\t/g, '\t').replace(/\\r/g, '\r')
        .replace(/%[sd]/g, function () { return rest[k++] != null ? rest[k - 1] : ''; });
      this.print(out);
    };
    cmds.whoami = function () { this.println('jondri'); };
    cmds.uname = function (args) {
      var all = args.indexOf('-a') >= 0;
      if (all) return this.println('Mesin XENO 1.0 web deep-field x86_64 GNU/Browser');
      if (args.indexOf('-r') >= 0) return this.println('1.0-web');
      if (args.indexOf('-m') >= 0) return this.println('x86_64');
      if (args.indexOf('-n') >= 0) return this.println('mesin');
      this.println('Mesin');
    };
    cmds.hostname = function () { this.println('mesin'); };
    cmds.date = function (args) {
      var d = new Date();
      if (args[0] === '+%s') return this.println(String(Math.floor(d.getTime() / 1000)));
      if (args[0] === '-u' || args[0] === '+%u') return this.println(d.toUTCString());
      this.println(d.toString());
    };
    cmds.uptime = function () { this.println(DIM + 'up ' + R + this._uptime() + DIM + ', 1 user, load average: 0.00' + R); };
    cmds.env = function () {
      var self = this;
      Object.keys(this.env).sort().forEach(function (k) { self.println(k + '=' + self.env[k]); });
    };
    cmds.export = function (args) {
      var self = this;
      args.forEach(function (a) {
        var eq = a.indexOf('=');
        if (eq > 0) self.env[a.slice(0, eq)] = a.slice(eq + 1);
      });
    };
    cmds.which = function (args) {
      var self = this;
      args.forEach(function (a) {
        if (self.commands[a]) self.println('/usr/bin/' + a);
        else self.println(DAN + 'which: not found: ' + R + a);
      });
    };
    cmds.seq = function (args) {
      var a = args.map(Number);
      var start = a.length > 1 ? a[0] : 1;
      var step = a.length > 2 ? a[1] : 1;
      var end = a.length > 1 ? a[a.length - 1] : a[0];
      if (!isFinite(start) || !isFinite(end) || step === 0) return;
      var out = [];
      if (step > 0) for (var i = start; i <= end; i += step) out.push(i);
      else for (var j = start; j >= end; j += step) out.push(j);
      for (var k = 0; k < out.length; k++) this.println(String(out[k]));
    };
    cmds.expr = function (args) {
      var expr = args.join(' ');
      if (!/^[-+*/%(). 0-9]+$/.test(expr)) return this.println(DAN + 'expr: syntax error' + R);
      try { /* eslint-disable no-new-func */ this.println(String(Function('return (' + expr + ')')())); }
      catch (e) { this.println(DAN + 'expr: syntax error' + R); }
    };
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
    cmds.man = function (a) {
      if (a[0] && this.commands[a[0]]) {
        this.println(B + a[0] + R + DIM + ' — a Mesin built-in. Run ' + R + AUR + 'help' + R +
          DIM + ' for the synopsis of every command.' + R);
      } else {
        this.println(DIM + 'man: no manuals — try `help` or `about`.' + R);
      }
    };

    return cmds;
  };

  // ── Misc helpers ───────────────────────────────────────────────────────
  MesinShell.prototype._pad = function (s, n) {
    s = String(s); while (s.length < n) s += ' '; return s;
  };
  MesinShell.prototype._padL = function (s, n) {
    s = String(s); while (s.length < n) s = ' ' + s; return s;
  };
  // Substitute $VAR / ${VAR} from the environment (used by echo / printf).
  MesinShell.prototype._expand = function (s) {
    var env = this.env;
    return String(s).replace(/\$\{(\w+)\}|\$(\w+)/g, function (m, a, b) {
      var key = a || b;
      return env[key] != null ? env[key] : '';
    });
  };
  // Shared body for head / tail.
  MesinShell.prototype._headTail = function (args, isHead) {
    var n = 10;
    var paths = [];
    for (var i = 0; i < args.length; i++) {
      if (args[i] === '-n') { n = parseInt(args[++i], 10) || 10; }
      else if (/^-\d+$/.test(args[i])) { n = parseInt(args[i].slice(1), 10); }
      else if (args[i].charAt(0) !== '-') paths.push(args[i]);
    }
    if (!paths[0]) return this.println(DIM + 'usage: ' + (isHead ? 'head' : 'tail') + ' [-n N] <file>' + R);
    var node = this._resolve(paths[0]);
    if (!node || node.type !== 'file') return this.println(DAN + (isHead ? 'head' : 'tail') + ': no such file: ' + R + paths[0]);
    var lines = node.content.replace(/\n$/, '').split('\n');
    var slice = isHead ? lines.slice(0, n) : lines.slice(-n);
    for (var j = 0; j < slice.length; j++) this.println(slice[j]);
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
