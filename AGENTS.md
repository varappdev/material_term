# Material Term

A terminal emulator in Kotlin Multiplatform and Compose Multiplatform. `README.md` has the modules, keys, settings
and known gaps; update it when one of those changes.

## Embeddable

`Terminal` has to work as a plain Compose component in other people's apps, Android included. The desktop app is only
its first user.

- `terminal-core` and `terminal-ui` use public, common Kotlin, coroutines and Compose APIs only. Skia, SDL, AWT, JVM
  classes, Material and Compose internals belong in `desktop-app`, and processes in `terminal-pty`.
- What a platform has to provide comes in as a parameter, like `onOpenLink` and `primarySelection` of `Terminal`.
- Both also have an Android target, which only gets compiled here. `InputField` is the one part that differs, as soft
  keyboards need a real `InputConnection`. Changes to it or to `TouchInput.kt` have to be tried on a device.

## How it fits together

Bytes from a `TerminalConnection` → `VtParser` → `Emulator` → `Screen` → immutable `TerminalFrame`s in
`TerminalSession.frames` → `TerminalRenderer`. Input goes back through `TerminalSession`.

- **The grid**: every character starts at a whole multiple of `CellMetrics.width`. Text is laid out in runs as long
  as possible for speed, so anything that isn't exactly one cell wide gets a layout of its own.
- **Clusters**: several code points share a cell only in mode 2027, because the program has to count widths the same
  way. `joins` looks at the cell before the cursor. ASCII skips it, as `Emulator.print` is the hottest path.
- **Row cache**: `TerminalRenderer` keeps prepared rows by `TerminalLine`. Whatever changes a row's look without
  changing its line, such as the palette or the cursor splitting a ligature, has to be handled outside that cache or
  clear it.
- **Ligatures** must not cross colours or the cursor. Skia only separates shaping for a different font or baseline,
  and not for other colours, spacing or font features, hence the tiny `ODD_SHIFT`.
- **Nerd Font icons** are two cells wide although programs count one. They use the next cell if it is blank.
  So do emoji that count as one, such as ❤️. `EmojiMetrics` fits the picture of an emoji, and not its wide margins.
- **Powerline symbols** fill the row, which is usually higher than the font. `Separators` draws the arrows and half
  circles. The font's others keep their own size, as in kitty: stretching them makes their pixel patterns uneven.
  `PowerlineFit` has how many cells each takes and where in them it goes, from Nerd Fonts' `font-patcher`.
- **Images**: each `Screen` has a `Graphics`, which answers the commands of kitty's graphics protocol. A placement is
  anchored to a line number, so it scrolls by itself while the history grows. Everything else that renumbers or moves
  rows has to tell `Graphics`. The emulator unpacks and decodes images itself, because it has to reply how that went.
- **Keys**: the UI reports whole key events and `InputEncoder` decides what to send, because only the session knows
  the modes of the program. Text still goes through the input method, and `KeyboardHandler` joins it with its key.
- **Cursor**: ncurses sends `CSI ? 12 l` whenever it shows the cursor, so that returns to the user's blinking setting
  instead of turning it off.

All text for the user is in `desktop-app/src/main/composeResources`, in every language. `values` is American and
complete. Those with a region, such as `values-en-rGB`, only have what differs from their language, and don't fall
back on each other. `values-zh-rTW` is complete, because the characters are others.

`desktop-app/.../window` is our own SDL3 window, because Compose's only knows X11. It uses Compose internals and
Skiko's GPU API, which makes it the first place to look after a Compose update. It must work on native Wayland, and
stay free of GTK.

Material 3 needs the rest of Compose at exactly its version, so `compose` in `gradle/libs.versions.toml` covers both.
It is an alpha on purpose, for Material 3 Expressive.

## Testing

```sh
./gradlew build allTests :terminal-pty:test                    # everything; needs no display
./gradlew :terminal-core:jvmTest --tests '*EmulatorTest'       # one class
```

Done means that this passes without compiler warnings, and that you have looked at a screenshot if anything visible
changed. Escape sequences go in `EmulatorTest`, those for images in `GraphicsTest`, input and pixels in `TerminalTest`.

### Screenshots

Run the app in a headless `cage`, away from the user's desktop and settings. The program in the terminal takes the
picture with `grim`, and the app closes when it ends:

```sh
D=$(mktemp -d)
cat > $D/shot.sh <<'EOF'
printf 'a => b \e[31mred\e[m\n'; sleep 1; grim "$1"
EOF
env -u DISPLAY -u WAYLAND_DISPLAY XDG_CONFIG_HOME=$D/config \
  WLR_BACKENDS=headless WLR_LIBINPUT_NO_DEVICES=1 WLR_RENDERER=gles2 \
  timeout 60 cage -- ./gradlew -q :desktop-app:run --args="bash $D/shot.sh $D/shot.png"
```

- Settings for the run go in `$D/config/material-term/settings.toml`; `Settings.kt` has the keys.
- `cage` shows our title bar; `MATERIAL_TERM_TITLE_BAR=0` hides it.
- Keys and clicks need a client of the Wayland virtual keyboard and pointer protocols (`xdotool` is for X11). The first
  key of a new virtual keyboard gets lost, so send a harmless one first.

### Speed

Being fast is a feature: in DOOM-fire it beats kitty. After changing the parser, the session or the renderer, compare
with the old code in alternating rounds at the same size (160x50), on the real display with nothing else running.
Measure two numbers, because output that is accepted isn't always drawn:

- Accepted: frames per second that a program can write.
- Drawn: `wl_surface.commit` lines per second with `WAYLAND_DEBUG=1`.

Include every letter in a random colour, the worst case for text layout.

## Conventions

- Comments are few, and give the reason rather than what the code does. Prose is plain British English.
- Commit and push only when the user asks. Commit messages follow Conventional Commits, with the module as the scope if
  only one is affected: `fix(terminal-ui): …`. Scopes are `terminal-core`, `terminal-ui`, `terminal-pty` and `desktop-app`.
