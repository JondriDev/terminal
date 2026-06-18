# Mesin

An Android terminal emulator built from first principles. Native Kotlin + C, no frameworks in the critical path.

## What it is

Mesin ("machine" in Indonesian) is a desktop-grade terminal emulator for Android. It spawns a real shell via a pseudo-terminal (PTY), parses VT100/ANSI escape sequences, and renders the terminal grid with Canvas.

It is the terminal node of the **JondriDev ecosystem** — one account, one mesh, one design language across every app.

## 🌐 Web demo

A browser can't `fork`/`exec` a real PTY — so Mesin also ships a **self-contained
web build** in [`web/`](web/) that reuses the same VT100/ANSI renderer model and
runs a simulated shell (`mesin-sh`) over it. Same Deep Field palette, same block
cursor, same key handling — minus the kernel.

> 🔭 **Live:** https://jondridev.github.io/mesin/

```bash
# It's static — no build step. Serve the folder and open it:
cd web && python3 -m http.server 8080   # → http://localhost:8080
```

The web terminal has a real cell grid + ANSI state machine ([`terminal.js`](web/terminal.js)),
the XENO 256-colour palette ported 1:1 from `TerminalColorScheme.kt`
([`palette.js`](web/palette.js)), and a line-editing shell with history,
tab-completion and an in-memory filesystem ([`shell.js`](web/shell.js)).

Built-in commands: `help` · `about` · `neofetch` · `ls` (`-la`) · `cd` · `pwd` ·
`cat` · `head` · `tail` · `tree` · `grep` · `wc` · `find` · `mkdir` · `touch` ·
`rm` · `cp` · `mv` · `echo` · `printf` · `env` · `export` · `which` · `date` ·
`uptime` · `whoami` · `uname` · `hostname` · `seq` · `expr` · `colors` ·
`history` · `clear` · `banner` · `man` · `open`. The on-screen key bar adds
Termux-style one-shot **CTRL** / **ALT** modifiers alongside Esc/Tab/arrows.
Try `help`, `neofetch`, `tree`, `colors`, `open hub`. Pushing to `main` auto-deploys
via [`.github/workflows/deploy-web.yml`](.github/workflows/deploy-web.yml)
(enable **Settings → Pages → Source → GitHub Actions** once).

## Architecture

```
MainActivity / ExtraKeysView        (UI + lifecycle)
          |
     TerminalView                    (Canvas rendering + input)
          |
     TerminalSession                 (3-thread I/O model)
          |
     TerminalEmulator                (ANSI/VT100 state machine)
          |
     JNI -> mesin.c                  (PTY: fork/exec/ioctl)
          |
     Linux kernel                    (pseudo-terminal device)
```

## Design — XENO "Deep Field"

Mesin ships the shared [XENO](https://github.com/JondriDev/design-system) palette so the
shell glows in the same bioluminescent language as the rest of the ecosystem:

| Role        | Color      | Hex        |
|-------------|------------|------------|
| Background  | Void       | `#03060E`  |
| Foreground  | Xenon glow | `#D6FBF4`  |
| Cursor      | Signal     | `#34F5D6`  |
| Green       | Aurora     | `#5CF0A8`  |
| Blue        | Ion        | `#4D9BFF`  |
| Magenta     | Plasma     | `#B06BFF`  |
| Cyan        | Signal     | `#34F5D6`  |

The full 256-color cube and grayscale ramp remain spec-accurate; only the 16 base
ANSI slots and the default fg/bg/cursor are retuned.

## Build

The app is built automatically by GitHub Actions on every push. Download the APK from the Actions tab -> latest run -> Artifacts -> `mesin-debug-apk`.

## License

TBD.
