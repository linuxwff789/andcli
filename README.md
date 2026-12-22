# andcli — AI-friendly Android UI automation CLI

Mika-style on-device automation without `uiautomator dump`:

- persistent `UiAutomation` connection in an `app_process` daemon (uid 2000 shell, no root needed if wireless-debug/Shizuku shell available; this build assumes `su` to switch to uid 2000)
- in-process accessibility tree read: **~5–10 ms** per `observe` (vs 2–4 s for `uiautomator dump`)
- event-driven `wait` (`--change`, `--text`, `--gone`, `--idle`) using `AccessibilityEvent` clock
- input injection via `UiAutomation.injectInputEvent` (tap/swipe/key), text via `ACTION_SET_TEXT`
- JSON-only output for LLM/tool use; refs (`@eN`) valid until next `observe`

## Build

Local: `./build.sh` (needs JDK 17+ and Android SDK platform 35 / build-tools 35.0.0).

CI: GitHub Actions workflow `.github/workflows/build.yml` builds `classes.dex`, packages `andcli` + `install.sh` + `classes.dex` into `andcli-dist.tar.gz`, and publishes it to a GitHub Release on `v*` tags.

## Install

```sh
# from source / downloaded dist
sh install.sh classes.dex
andcli start
andcli observe
```

## Commands

```
andcli start | stop | status | info
andcli observe [--max N] [--texts] [--pretty]
andcli find <text> [--max N]
andcli tap <x> <y> | @eN [--hold MS]
andcli swipe <x1> <y1> <x2> <y2> [--ms MS]
andcli key <back|home|recents|enter|tab|delete|esc|up|down|left|right|space|paste|wakeup|sleep|CODE>
andcli text <string> [--ref @eN]
andcli launch <package>
andcli wait --change | --text S | --gone S | --idle [--timeout MS] [--quiet MS]
andcli screenshot [path]
andcli sh <cmdline>
andcli bench
```

All commands print a single JSON object; exit code 1 when `ok=false`.

## Notes

- `observe` returns `elements` with `ref`, `role`, `text`, `bounds`, `center`, flags (`clickable/editable/scrollable/...`), plus `focus`, `windows`, `hash`, and `timing` (`total_ms/windows_ms/tree_ms/serialize_ms`).
- `tap @eN` resolves against the last `observe` snapshot.
- `text` uses `ACTION_SET_TEXT` on the focused editable node (or `--ref @eN`), so Chinese/CJK works without an IME; ASCII falls back to injected key events.
- Requires Android 10+ (API 29+) and shell uid 2000. On rooted devices the CLI starts the daemon with `su -c 'su 2000 -c ...'`.
