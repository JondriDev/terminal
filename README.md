# Mesin

An Android terminal emulator built from first principles. Native Kotlin + C, no frameworks in the critical path.

## What it is

Mesin ("machine" in Indonesian) is a desktop-grade terminal emulator for Android. It spawns a real shell via a pseudo-terminal (PTY), parses VT100/ANSI escape sequences, and renders the terminal grid with Canvas.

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

## Build

The app is built automatically by GitHub Actions on every push. Download the APK from the Actions tab -> latest run -> Artifacts -> `mesin-debug-apk`.

## License

TBD.
