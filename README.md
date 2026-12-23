# Material Term

A terminal emulator in Kotlin Multiplatform and Compose Multiplatform. The app here is for the desktop, and only
two small modules know that. The other two also have an Android target.

| Module | What it is |
| --- | --- |
| `:terminal-core` | The emulator: escape sequences, screen, history, encoding of input, and `TerminalSession`. Common Kotlin, and only needs coroutines. |
| `:terminal-ui` | `Terminal`, a composable that shows a session. Common Compose, without Material. |
| `:terminal-pty` | `PtyConnector`, which runs a shell in a pseudo-terminal of the computer with pty4j. JVM desktop only. |
| `:desktop-app` | A window with a terminal in the colours of Material 3. The window is made with [SDL](https://libsdl.org), because Compose's own only knows X11. |

## Running

Needs JDK 17 or later. It runs on Wayland on Linux if it can, and `SDL_VIDEO_DRIVER=x11` makes it use X11. The
window has the class `material-term`. The bell needs `pw-play` or `paplay`, and the sounds of freedesktop.org. It
also marks the window as wanting attention while another one has the focus, even with the sound turned off, and
our title bar shows 🔔 until it gets the focus.

It doesn't use GTK. It draws its own title bar on desktops that leave that to the windows, such as GNOME.
`MATERIAL_TERM_TITLE_BAR=1` always shows it, and `0` never does.

`desktop-app/.../window` connects SDL with Compose. It uses parts of Compose that are internal, so a new version
of Compose may need changes there.

```sh
./gradlew :desktop-app:run                  # your $SHELL
./gradlew :desktop-app:run --args="htop"    # or another program
./gradlew allTests :terminal-pty:test       # needs a Unix, and no display
```

On Arch Linux, this builds and installs a package of the checkout, with an entry for the menu of the desktop:

```sh
cd packaging/arch && makepkg -si
```

It starts with the newest Java in `/usr/lib/jvm`, whichever is the default. `MATERIAL_TERM_JAVA_HOME=/usr/lib/jvm/java-21-openjdk`
chooses another. From Java 21 on it uses the generational ZGC, which hardly ever pauses the app.
`MATERIAL_TERM_ZGC=0` turns that off, which saves about 120 MB and some CPU time.

| Keys | |
| --- | --- |
| Ctrl+, | Open or close the settings |
| Ctrl+Shift+C, Ctrl+Shift+V | Copy and paste |
| Middle click | Paste what was selected last, in any program |
| Shift+Page Up, Shift+Page Down | Scroll through the history |
| Ctrl+click | Open a link: an address in the text, or what a program has marked as one (OSC 8) |
| Shift+mouse | Select text, scroll, paste, or open links (with Ctrl) while a program uses the mouse |

The size in columns and rows shows in the middle for a moment whenever it changes.

Programs can copy to the clipboard with OSC 52, also through SSH, but not read it. They get all buttons and both
directions of the wheel if they ask for the mouse.

Programs that report their progress (OSC 9;4), such as cargo, get a wavy bar at the top. It is flat while they are paused
and after they have failed. `TERM_FEATURES=P` tells them that they can. `printf '\e]9;4;1;60\a'; sleep 5` is a way to
try it.

Programs can show images with the [graphics protocol of kitty](https://sw.kovidgoyal.net/kitty/graphics-protocol/),
including animations, Unicode placeholders and relative placements. `kitten icat picture.png` is a way to try it.
They can't read images back. Images in shared memory only work on Linux, and files anywhere.

Programs can tell all keys apart with the [keyboard protocol of kitty](https://sw.kovidgoyal.net/kitty/keyboard-protocol/),
such as Tab from Ctrl+I, and learn when keys repeat and are released. They have to ask for it, as Neovim and fish do.
The shortcuts above stay with the terminal. `kitten show-key -m kitty` shows what programs get.

Programs that turn on mode 2027 get flags, skin tones, families and other characters of several code points as one
character, in one or two cells. `printf '\e[?2027h'` does so in a shell, whose line editor may then lose track of the
cursor after such a character.

## Settings

Language, theme, colours, font and its size, opacity of the background, cursor, length of the history, and the bell.
Ctrl+, opens them, and so does the gear in the title bar where there is one. They are kept in
`~/.config/material-term/settings.toml` on Linux, in `~/Library/Application Support/material-term` on macOS
and in `%APPDATA%\material-term` on Windows. Changes to the file show as soon as
it is saved, and a mistake in it shows at the bottom of the window. The settings pane only writes what you change there,
and keeps your comments, but it sorts the keys. New colours fade in, except for text. The pane and our title bar are in
Google Sans Flex, which comes with the app, with rounded headings.

```toml
theme = "dark"

[font]
family = "JetBrainsMono Nerd Font"
size = 11
```

The size of the font is in points, as in kitty and other programs, and can have a fraction such as `11.25`. A point is
1/72 of an inch, and an inch 96 pixels times the scale of the display. Hinting and antialiasing follow fontconfig where
there is one.

A `settings.properties` of an earlier version is taken over once, and not used after that.

The colours are the standard ones of Material 3, those of a theme, or made from a colour, style and contrast of your
own. To have those of an Android device, copy what this prints and choose "Paste JSON" in the settings:

```sh
adb shell settings get secure theme_customization_overlay_packages
```

It doesn't include the contrast. Devices older than Material 3 Expressive look the same with "Material 3" as the version.
The 16 colours that programs choose from stay as they are, except with a theme.

### Colour themes

Ayu, Catppuccin, Dracula, Everforest, GitHub, Gruvbox, Kanagawa, Monokai, Nord, One Dark/Light, Rosé Pine, Solarized and
Tokyo Night are built in, some of them in several versions. Choose "Theme" under "Colours", or set it in the file:

```toml
[colors]
source = "theme"
theme = "gruvbox"
```

Many have dark and light colours, and `theme = "dark"` at the top of the settings chooses as usual. The menu only
offers those that have the colours for it, so Catppuccin Latte is missing while it is dark, and Nord while it is light.
If one of them is chosen already, its fallback stands in until the mode changes back: Latte for Mocha, for example.

To add your own, save it as `themes/my-theme.toml` next to `settings.toml`. It is then called `my-theme` in the settings,
and shows up in the menu as soon as it is saved, and so do changes to it. One with the name of a built-in theme
replaces it. [Theirs](desktop-app/src/main/resources/themes) are the same kind of file, and good to start from:

```toml
name = "My Theme"           # in the menu; optional
fallback = "gruvbox"        # if it is only dark or only light; optional, and otherwise the most similar theme

[dark]                      # or [light], or both
foreground = "#CDD6F4"
background = "#1E1E2E"
accent = "#CBA6F7"          # for the settings and the like; optional, like the next two
cursor = "#F5E0DC"
selection = "#353749"       # behind text that keeps its colour
ansi = [                    # black, red, green, yellow, blue, magenta, cyan, white, and then the bright ones
    "#45475A", "#F38BA8", "#A6E3A1", "#F9E2AF", "#89B4FA", "#F5C2E7", "#94E2D5", "#A6ADC8",
    "#585B70", "#F37799", "#89D88B", "#EBD391", "#74A8FC", "#F2AEDE", "#6BD7CA", "#BAC2DE",
]
```

### Languages

English (US, UK, Australia and Canada), Spanish, French, German (Germany and Switzerland), Portuguese (Portugal and
Brazil), Chinese (simplified and traditional) and Japanese. The app follows the system, and is in American English if it
doesn't speak that language. `language = "ja"` at the top of the settings chooses another: `en-US`, `en-GB`, `en-AU`,
`en-CA`, `es`, `fr`, `de`, `de-CH`, `pt-PT`, `pt-BR`, `zh-CN`, `zh-TW`, `ja` or `system`.

The texts are in `desktop-app/src/main/composeResources`. A new language needs a `strings.xml` there and an entry in
`Language.kt`. Details of mistakes in TOML, and what programs print, stay as they are.

### Other settings

The opacity leaves text and the backgrounds that programs choose as they are. It needs a desktop that can show
transparent windows, which on X11 takes a compositor.

Ligatures show if the font has them, except across two colours and under the cursor.

The settings are made with Material 3 Expressive, which is why the project uses an alpha version of Compose.

## Shell integration

bash, zsh, fish and PowerShell get a small script from `desktop-app/resources` when the terminal starts them, along
with your own configuration. Nothing needs to be installed or changed for that. The cursor then returns to the one in
the settings at every prompt, whatever the last program has left behind, and the progress bar of a program that
crashed goes away. In vi mode fish chooses the shape by itself, and this makes it blink if the settings say so. Your
own `fish_cursor_insert` and the like come first.

## Using it in another app

`TerminalConnection` is all that a backend has to implement: read, write, resize and close. If its programs run on
the same computer, `readImage` lets them leave images in files instead of sending them. Images may take 320 MB for
each of the two screens, so choose a smaller `maxImageBytes` for `TerminalSession` where memory is short.

```kotlin
val session = TerminalSession(scope, connector = { size -> MyConnection(size) })

Terminal(session, Modifier.fillMaxSize())
```

A `FontFamily` doesn't know its name, so `session.setFont(name, points)` tells programs that ask, such as fastfetch.
They ask with XTGETTCAP for `kitty-query-font_family` and `kitty-query-font_size`, as they would ask kitty.

`Terminal` doesn't draw a progress bar, so that yours can look and be where you like. `session.progress` is a `StateFlow`
with what the program reports, and null while there is nothing to show. With Material, for example:

```kotlin
val progress by session.progress.collectAsState()

progress?.let { (fraction, status) ->
    val color = if (status == TerminalProgress.Status.Failed) colorScheme.error else colorScheme.primary
    if (fraction == null) LinearProgressIndicator(color = color)
    else LinearProgressIndicator({ fraction }, color = color)
}
```

`ProgressBar.kt` in `:desktop-app` is the wavy one. The progress of a program that crashed stays until another
one reports, unless your shell sends `\e]9;4;0\a` with its prompt.

For Android:

1. Building the Android target needs the Android SDK.
2. Write a `TerminalConnection`, for example around the console streams of a virtual machine. A serial console
   has no size, so programs in it need another way to learn it, such as `stty`.
3. Add a row of keys for Escape, Ctrl, Tab and the arrows, which call `session.press` and `session.type`. An
   `inputInterceptor` sees what the keyboard sends first, for example to add a Ctrl that is held on that row.
4. Pass `touchGestures` to say what a tap and a pinch do. Holding a finger selects text, with handles.
5. Pass a `TerminalState` to draw your own buttons next to the selection.

## What is missing

- Characters of several code points, such as flags, skin tones and families, show as their parts unless the program
  turns on mode 2027. Most programs that don't also count them that way.
- Whether ❤ or ⚡ shows as text or as an emoji is up to the fonts, because Skia ignores what the program asks for.
- In the keyboard protocol of kitty: keys from F13 on, media keys, and the number pad as such without Num Lock. Keys
  that Compose has no name for, such as ß, count as another key with Shift if that types something unrelated.
- The shell integration doesn't reach shells that other shells start, through SSH for example, nor bash as a login
  shell, which it is on macOS. There the progress bar of a program that crashed stays. In fish's vi mode, a change to
  the blinking only shows in a new window.
- Tabs and search.

`tools/generate-width-table.py` writes the tables of character widths and of what forms one
character again for a newer Unicode. It downloads what Python doesn't have.

## Licence

Licensed under either of the [Apache License, Version 2.0](LICENSES/Apache-2.0) or the [MIT license](LICENSES/MIT), at
your option.

Google Sans Flex, in `desktop-app/src/main/composeResources/font`, is under the
[SIL Open Font License 1.1](LICENSES/OFL-1.1).

The icon in `packaging/icons` is Terminal from Google's Material Symbols, under the Apache License, Version 2.0.

Unless you explicitly state otherwise, any contribution intentionally submitted for inclusion in the work by you, as
defined in the Apache-2.0 license, shall be dual licensed as above, without any additional terms or conditions.
