# andcli

**AI-friendly Android UI automation CLI with an in-process `UiAutomation` daemon.**

[English](#english) · [中文](#中文)

---

<a id="english"></a>
## English

### What it is

`andcli` is a Mika-style Android UI automation toolkit:

- A persistent `app_process` daemon (**uid 2000 / shell**) holds a live `UiAutomation` connection. It reads the accessibility tree in-process (**~5–10 ms** per `observe`, versus 2–4 s for `uiautomator dump`).
- Input injection (`tap` / `swipe` / `key` / `text`) goes through `UiAutomation` / `InputManager`, with `ACTION_SET_TEXT` for CJK text.
- All CLI responses are JSON objects with `ref` (`@eN`), semantic `hash`, `timing`, `changed`, `stable`, and explicit error codes.
- Event-driven waits (`--change`, `--text`, `--gone`, `--idle`, `--stable`) replace fixed sleeps.
- Virtual displays, a draggable floating preview overlay, keep-awake, ML Kit OCR, an in-APK command entry, and a Material 3 setup wizard are included.

### Architecture

```
andcli App (com.andcli)
  ├─ Shizuku SDK / bundled adb / notification pairing / MD3 settings + wizard
  ├─ starts daemon as uid 2000 (shell) via Shizuku or adb shell
  └─ OcrService (ML Kit Chinese + Latin, 127.0.0.1:17892)

UiDaemon (app_process, uid 2000, SELinux u:r:shell:s0)
  ├─ persistent UiAutomation (tree read / input / screenshot)
  ├─ virtual displays, overlay, keep-awake, OCR bridge
  └─ TCP 127.0.0.1:17891, token-authenticated JSON lines

Termux CLI (~/bin/andcli, Python)
  └─ connects to 127.0.0.1:17891 using /data/local/tmp/andcli/token
     (no root / rish / Shizuku in Termux is required while the daemon is running)
```

### Install

Release assets (from GitHub Releases): `andcli-dist.tar.gz`, `app-debug.apk`, `classes.dex`, `classes.dex.sha256`.

```sh
# Install the APK (debug-signed build)
adb install -r app-debug.apk
# or on device with shell/root:
# pm install -r app-debug.apk

# Install CLI from the dist tarball
tar xzf andcli-dist.tar.gz
sh install.sh classes.dex        # installs ~/bin/andcli + classes.dex
```

Requirements: Android 10+ (API 29+); a shell identity (uid 2000) via Shizuku, wireless debugging, adb shell, or root.

### Start the daemon

#### Option A — Shizuku, recommended rootless path (no rish, no file copying)

1. Start Shizuku (for a truly rootless setup, start Shizuku via wireless debugging so its server runs as `uid=2000`; if Shizuku was started by root, the server has root capabilities and is not a rootless setup).
2. Open the **andcli App** → **配置向导** (Setup wizard) or Settings → **Shizuku 授权并启动 daemon**.
3. The system shows “要允许andcli使用 Shizuku吗？” → allow. The permission is granted to `com.andcli`.
4. The App uses `IShizukuService.newProcess` to launch the daemon as `uid=2000` and writes `/data/local/tmp/andcli/{token,control,start.sh}` (control = `shizuku`).
5. Termux CLI now works directly:

```sh
export PATH=$HOME/bin:$PATH
export ANDCLI_NO_SU=1
andcli info        # {"ok":true,"cmd":"info","uid":2000,...}
```

Notes:
- No `rish`, no root, and no Shizuku in Termux are required for normal CLI usage. Termux only reads `/data/local/tmp/andcli/token` and talks to `127.0.0.1:17891`.
- If the daemon dies or the device reboots, Termux alone cannot restart it without root/rish/adb; open the App and press **Shizuku 授权并启动 daemon** again, then CLI resumes.
- Do **not** copy `rish` into `com.andcli`'s private directory: Android private dirs are per-UID and Termux cannot enter them. The App's Shizuku mode does not use `rish` at all.

#### Option B — Wireless-debugging pairing wizard (bundled adb, no Termux needed)

1. Connect WLAN and enable Developer options + Wireless debugging.
2. App → 配置向导 → **开始配对**. The App posts a high-priority notification with a `RemoteInput` action 「输入配对码」 and starts `NsdManager` mDNS discovery for `_adb-tls-pairing._tcp` and `_adb-tls-connect._tcp`.
3. In system Wireless debugging tap **使用配对码配对设备** and **keep that dialog open**.
4. Pull down the notification shade and use **输入配对码** in the notification to submit the 6-digit code. Do not return to the App to type it, or the pairing dialog closes and the code changes.
5. `PairingReceiver` → `PairingService` runs the bundled arm64 adb (`adb pair`, `adb connect`), writes `/data/local/tmp/andcli` files and starts the daemon as `uid=2000`. Wrong/expired codes re-post the notification action for another attempt.

The App contains a 64-bit adb (`jniLibs/arm64-v8a/libadb.so` and its shared library dependencies) and sets `LD_LIBRARY_PATH` to the app native library dir.

#### Option C — Root / shell / Termux rish / Termux adb

```sh
# root (KernelSU/Magisk): CLI spawns daemon via su -> su 2000
andcli start --via root

# CLI-side rish (optional; Termux must be authorized in Shizuku)
andcli start --via shizuku

# wireless adb in Termux (android-tools installed and paired/connected)
andcli start --via adb

# already inside adb shell / rish (uid 2000)
ANDCLI_NO_SU=1 andcli start --via shell
```

Optional CLI-side `rish` without root (only if you want Termux to start the daemon itself):
```sh
APK=$(pm path moe.shizuku.privileged.api | head -1 | cut -d: -f2)
unzip -o -j "$APK" assets/rish assets/rish_shizuku.dex -d "$HOME"
chmod 755 ~/rish
chmod 400 ~/rish_shizuku.dex        # Android 14+: app_process rejects writable dex
sed -i 's/"PKG"/"com.termux"/' ~/rish
~/rish -c id                        # authorize Termux in Shizuku; expect uid=2000(shell)
```
Put both files in the same directory (Termux's own `$HOME`); set Shizuku and Termux battery optimization to unrestricted if `rish` times out.

### Background service idle timeout & auto-restart

- `UiDaemon` exits itself after **120 s** of inactivity. Idle means: no authenticated client request, no overlay shown, no virtual display, and no held keep-awake lock. Active overlay / virtual display / `keepawake on` keeps it alive.
- `andcli info` reports `idle_timeout_ms` and `idle_ms`. For direct debug launches, override with `--idle-timeout-ms MS` or env `ANDCLI_DAEMON_IDLE_MS` (`0` disables).
- On the next CLI call, `andcli` auto-starts the daemon (`start()`): root / rish / adb depending on control mode. When `control=shizuku`, it first sends the token-checked broadcast `com.andcli.action.START_DAEMON` to `com.andcli`; the App starts the daemon via its own Shizuku permission. This works with **no root, no rish and no Shizuku in Termux**; the next command takes ~1–3 s and prints only its own JSON result.
- `OcrService` is started on demand (e.g. `andcli ocr`) and stops itself after **120 s** without OCR requests; it is `START_NOT_STICKY`, so the notification disappears when idle and the next `ocr` call starts it again automatically. Opening `MainActivity` no longer starts OCR.
- `PairingService` stops itself after pairing; virtual displays have their own `--idle-timeout`; transient waits never trigger daemon idle exit while a request is being processed.

### Verify

```sh
andcli status
andcli info
andcli control
```

Daemon files: `/data/local/tmp/andcli/token` (auth), `control` (selected mode), `start.sh`, `daemon.pid`, `daemon.log`, `control_status.json`.

### Control modes and environment

App Settings and `andcli settings` persist:

- `close_action`: `hide` | `destroy` | `stop_app`
- `control_mode`: `auto` | `root` | `shizuku` | `adb` | `shell`
- overlay defaults: `width` (120–1000), `x`, `y`, `opacity` (30–100)

`auto` order in CLI: root → current shell (uid 2000) → Shizuku (`rish`) → wireless adb (`adb`). The App writes the selected mode to `/data/local/tmp/andcli/control`; CLI reads it unless overridden.

| Env var | Purpose |
|---|---|
| `ANDCLI_DISPLAY=N` | Default display id |
| `ANDCLI_CONTROL=auto\|root\|shizuku\|adb\|shell` | Override control file mode |
| `ANDCLI_NO_SU=1` | Do not use `su` for auto/start; use shell |
| `ANDCLI_ADB` / `ANDCLI_ADB_SERIAL` | adb path / serial |
| `ANDCLI_USE_DEX=1` | Force `classes.dex` instead of APK classpath |
| `ANDCLI_DEX` | Explicit classes.dex path |

### CLI command reference

```text
andcli start | stop | status | info
andcli observe [--max N] [--texts] [--depth N] [--filter S] [--pretty] [--display N]
andcli find <text> [--max N]
andcli tap <x> <y> | tap @eN [--hold MS] [--verify] [--wait-change] [--wait-stable]
andcli tap-text <text> [--display N] [--exact] [--find-timeout MS] [--wait-change] [--wait-stable]
andcli swipe <x1> <y1> <x2> <y2> [--ms MS] [--verify] [--wait-change] [--wait-stable]
andcli key <back|home|recents|enter|tab|delete|esc|up|down|left|right|space|paste|wakeup|sleep|CODE>
andcli text <string> [--ref @eN]
andcli launch <package> [--display N]
andcli wait --change | --text S | --gone S | --idle | --stable [--timeout MS] [--quiet MS] [--samples N] [--interval MS] [--display N]
andcli screenshot [path] [--display N]
andcli sh <cmdline>
andcli clipboard [get] | clipboard set <text> | clipboard clear [--json]
andcli vdisplay create [--width W] [--height H] [--dpi D] [--idle-timeout MS]
andcli vdisplay destroy [id|--all] | andcli vdisplay list
andcli overlay show [--display N] [--x X] [--y Y] [--width W] [--height H]
andcli overlay hide | overlay status
andcli settings [set close_action=hide|destroy|stop_app control_mode=auto|root|shizuku|adb|shell width=300 x=30 y=260 opacity=100]
andcli control | andcli start [--via auto|root|shizuku|adb|shell] | andcli wizard [auto|root|shizuku|adb|shell]
andcli do '<json array>' [--file PATH] [--continue]
andcli keepawake on | off | auto | status
andcli ocr [--display N] [--lang chi_sim+eng] [--psm 6] [--min-conf 30] [--text-only]
andcli stats | bench
```

All screen commands accept `--display N` (default `0` = main screen). All commands print one JSON object; exit code is 1 when `ok=false`.

### AI-friendly behavior

- `observe` returns `elements` with `ref`, `role`, `text`, `bounds`, `center`, flags (`clickable/editable/scrollable/...`), plus `focus`, `windows`, `hash`, `timing` (`total_ms/windows_ms/tree_ms/serialize_ms`). `@eN` refs are valid until the next `observe`.
- Semantic `hash` includes only `TYPE_APPLICATION` windows (status bar / clock / notification animations do not cause false `changed`).
- `wait --change` returns as soon as the app-window hash changes; `--quiet` is opt-in for constant-animation pages.
- `wait --stable [--timeout 1500] [--quiet 120] [--interval 60] [--samples 2]`: samples the structural hash and relevant accessibility-event quiet time; returns `stable`, `stable_ms`, `quiet_ms`, `stable_samples`.
- `tap/swipe/key/tap-text --wait-change` waits for the first hash change; `--wait-stable` waits for change then stability; returns timings.
- `tap-text` loops inside the daemon until matching text appears (`--find-timeout 3000` default; `0` = single shot; up to 10000+ for slow pages), returns `polls`, `find_ms`, `inject_ms`.
- `--verify` compares before/after hash. Input guard rejects injection with `display_not_interactive` instead of silently losing events.
- Text entry uses `ACTION_SET_TEXT` on the focused editable node (or `--ref @eN`), with ASCII key-event and clipboard-paste fallbacks.
- `do` executes a JSON array of daemon requests sequentially; `--continue` keeps going after a failed item.

### Virtual display (background automation)

```sh
andcli vdisplay create --width 1080 --height 2400 --dpi 356
# -> {"ok":true,"display":6,...}
andcli launch com.autonavi.minimap --display 6
andcli tap-text 搜索 --display 6 --wait-change
andcli observe --display 6
andcli screenshot ~/tmp/vd.png --display 6
andcli vdisplay destroy 6
```

- Created via shell `DisplayManager` with hidden virtual-display flags, `setWindowingMode(1)`, local IME policy, and an `ImageReader` thumbnail/frame cache.
- Apps launch with `am start --display N`; tree reads and input target that display only.
- Max 8 virtual displays (`too_many_displays`); `--idle-timeout` auto-destroys after inactivity; `vdisplay destroy --all` cleans up and releases keep-awake.
- Main display stays usable while the app runs in the background on a virtual display.
- If the main screen is off, `keepawake on`/`auto` holds a `PARTIAL_WAKE_LOCK` (`andcli:keep`) and pulses per-display `userActivity`; input guards check display interactivity.

### Virtual-display manager in the App

Settings → **虚拟屏管理** lists every active virtual display and the one currently in use:

- Summary line: `当前使用：虚拟屏 #N · W×H · DPIdpi · 小窗显示中 / 未显示`
- One compact row per display (`#N · W×H · DPIdpi`, plus `小窗显示中` / `暂无画面`): tap the row to select it as current, or use the row buttons **小窗** (show overlay on that display) and **销毁** (destroy it)
- **新建虚拟屏** creates 1080×2400 @356dpi and selects it; **刷新列表** re-reads daemon state
- The selected display is persisted in App prefs (`selected_display`); `打开小窗` / `销毁虚拟屏` in 悬浮窗控制 use the selected display; when an overlay is shown, its display becomes the current one
- Destroying the display that owns the overlay automatically hides the overlay

### Floating preview overlay

The App Settings configure overlay defaults and close behavior:

- Close action: `仅关闭小窗` (`hide`) / `销毁虚拟屏` (`destroy`) / `停止应用` (`stop_app`, force-stops the app on that virtual display after destroying it).
- Default width (120–1000 px), top-left X/Y, opacity (30–100%).
- `overlay show` without explicit values uses saved defaults, clamped to the screen.
- Drag to move, bottom-right handle resizes with aspect ratio, edges snap, top-right `×` closes (**~200 ms**, no waiting deadlock).
- `overlay status` reports `shown`, `display`, `has_frame`, `ticks`, `opacity`, `close_action`, `last_close`.
- Live virtual-display frames are throttled (200 ms visible, 800 ms hidden); one reusable thumbnail Bitmap/Canvas per overlay.

```sh
andcli vdisplay create
andcli launch com.miui.home --display 6
andcli overlay show --display 6 --x 40 --y 200 --width 300
andcli overlay status
andcli overlay hide
```

### OCR

```sh
andcli ocr --display 6 --text-only
andcli ocr --display 6 --lang chi_sim+eng --psm 6 --min-conf 30
```

- Primary engine: ML Kit Text Recognition v2 Chinese + Latin in the APK (`OcrService`, foreground service on `127.0.0.1:17892`). The daemon forwards screenshots and can auto-start the service.
- Fallback: Termux `tesseract` if installed (`pkg install tesseract` + `chi_sim.traineddata`), parsed from TSV to text/bounds/center/confidence.
- Typical ML Kit latency ~0.3–0.5 s; Tesseract ~0.5–4 s.

### In-APK command entry

**ContentProvider:**
```sh
content call --uri content://com.andcli/exec --method exec \
  --arg '{"cmd":"observe","display":6}'
content call --uri content://com.andcli/exec --method text --arg '充电桩'
```
Result is returned in Bundle field `result` (JSON) and `ok`.

**Native CLI class via `app_process`:**
```sh
APK=$(pm path com.andcli | cut -d: -f2)
CLASSPATH=$APK app_process /system/bin com.andcli.CliMain observe --display 6
CLASSPATH=$APK app_process /system/bin com.andcli.CliMain tap @e12 --display 6 --verify
```
Supports `observe find tap swipe key text launch wait screenshot ocr vdisplay overlay keepawake info stats sh exec '<json>' ping`; exit code 1 when `ok=false`.

### Permissions, security, limitations

- **No AccessibilityService and no App overlay permission**: the daemon runs as uid 2000 (`u:r:shell:s0`), which has `UiAutomation`, input injection, and overlay capability; `com.andcli` does **not** need the system accessibility toggle or `SYSTEM_ALERT_WINDOW`.
- App manifest permissions: `INTERNET`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`, `POST_NOTIFICATIONS`, `ACCESS_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE`, `ACCESS_NETWORK_STATE`; `ShizukuProvider` + `<queries>` for `moe.shizuku.privileged.api`.
- Daemon requires the 32-hex token from `/data/local/tmp/andcli/token`; `CommandProvider` is restricted to UID 0 / 2000 / self and validates callers. Exported `DaemonStartReceiver` (`com.andcli.action.START_DAEMON`) only accepts the current token and only when control mode is `shizuku`; it asks the already-authorized App to start the daemon.
- Multi-user spaces (`user 10`, 壶中界 etc.): packages are per-user; Shizuku installed only in the main space is not visible in another space. The App detection shows current `user N`.
- Wireless debugging requires WLAN. Keep the system pairing dialog open while entering the pairing code from the notification; returning to the App changes/closes the code.
- Main-display automation is blocked by keyguard as usual; use a virtual display for background/keyguard work.
- Do not leave IceBox or similar input-sink apps on a virtual display (known to cause global touch blockage). Recovery: force-stop that package, `vdisplay destroy --all`, `overlay hide`, restart daemon.
- If `Shizuku` service was started by root, processes launched via Shizuku are root, not a rootless shell; verify `shizuku_server` has `uid=2000` and `u:r:shell:s0`.
- On this Android 14 device `IPowerManager.wakeUpWithDisplayId` is absent; if the whole device enters Dozing, wake the main screen or keep a virtual display awake.

### Recent changes

- **v0.17.11** — clipboard read/write CLI: `andcli clipboard [get]`, `clipboard set <text>`, `clipboard clear` (daemon calls the clipboard binder as `com.android.shell`, which holds `READ_CLIPBOARD_IN_BACKGROUND`; returns empty while the screen is locked, as Android forbids clipboard access then); `andcli start` prefers a locally built `classes.dex` newer than the installed APK.
- **v0.17.10** — App 虚拟屏管理 card (list active displays, current-used summary, per-display 小窗/销毁, new/refresh, selected display reused by overlay controls; destroying overlay display hides overlay).
- **v0.17.9** — clearer status card wording (`当前模式`, `后台服务`, `可用性`, `WLAN`), selecting a mode radio applies/switches immediately (no need to press Save first) with an instant status refresh; detection no longer blocks on slow sandbox subprocess probes.
- **v0.17.8** — fix switching control mode in the App: saving now pushes `settings_set` to the daemon (uid 2000) and falls back to Shizuku shell to write `/data/local/tmp/andcli/control`, so selecting Root / Shizuku / ADB / Shell actually persists and CLI uses the new mode on next start.
- **v0.17.7** — background idle shutdown: daemon exits after 120 s idle (when no overlay/vdisplay/keepawake), OcrService exits after 120 s idle, next CLI call auto-restarts (including token-checked broadcast to the App for App-side Shizuku); OCR auto-starts service directly.
- **v0.17.6** — Material 3 settings + setup wizard (cards, pill buttons, compact status card, concise detection dialog, 2×2 appearance fields).
- **v0.17.5** — real App-side Shizuku SDK integration (`ShizukuProvider`, `IShizukuService.newProcess`), App permission actually starts daemon as uid 2000; newProcess env fix; no rish needed.
- **v0.17.4 / v0.17.3** — Shizuku package visibility fix (`<queries>`), version + rish status, multi-user note.
- **v0.17.1 / v0.17.2** — notification RemoteInput wireless-debugging pairing, bundled arm64 adb, mDNS port discovery; environment status card and detection dialog.

---

<a id="中文"></a>
## 中文

### 这是什么

`andcli` 是一个仿 Mika 的 Android UI 自动化工具：

- 常驻 `app_process` daemon（**uid 2000 / shell**）持有持久 `UiAutomation` 连接，在进程内读取无障碍树（单次 `observe` 约 **5–10 ms**，而 `uiautomator dump` 需要 2–4 秒）。
- 输入注入（`tap` / `swipe` / `key` / `text`）走 `UiAutomation` / `InputManager`；中文用 `ACTION_SET_TEXT`。
- 所有 CLI 输出都是 JSON，带 `ref`（`@eN`）、语义 `hash`、`timing`、`changed`、`stable` 和明确的错误码。
- 事件驱动等待（`--change`、`--text`、`--gone`、`--idle`、`--stable`）替代固定 `sleep`。
- 内置虚拟屏、可拖拽悬浮小窗、保持唤醒、ML Kit OCR、APK 内命令入口和 Material 3 配置向导。

### 架构

```
andcli App (com.andcli)
  ├─ Shizuku SDK / 内置 adb / 通知配对 / MD3 设置与向导
  ├─ 通过 Shizuku 或 adb shell 以 uid 2000(shell) 启动 daemon
  └─ OcrService（ML Kit 中文 + 拉丁，127.0.0.1:17892）

UiDaemon（app_process，uid 2000，SELinux u:r:shell:s0）
  ├─ 持久 UiAutomation（读树 / 注入 / 截图）
  ├─ 虚拟屏、悬浮窗、keep-awake、OCR 桥
  └─ TCP 127.0.0.1:17891，token 鉴权的 JSON 行协议

Termux CLI（~/bin/andcli，Python）
  └─ 读取 /data/local/tmp/andcli/token 连接 127.0.0.1:17891
     （daemon 在线时 Termux 不需要 root / rish / Shizuku）
```

### 安装

GitHub Release 资产：`andcli-dist.tar.gz`、`app-debug.apk`、`classes.dex`、`classes.dex.sha256`。

```sh
# 安装 APK（debug 签名包）
adb install -r app-debug.apk
# 或在设备上：
# pm install -r app-debug.apk

# 安装 CLI（从 dist 包）
tar xzf andcli-dist.tar.gz
sh install.sh classes.dex        # 安装 ~/bin/andcli + classes.dex
```

要求：Android 10+（API 29+）；具备 shell 身份（uid 2000）：Shizuku、无线调试、adb shell 或 root 均可。

### 启动 daemon

#### 方式 A — Shizuku（推荐免 root 路径，不需要 rish，不复制任何私有目录文件）

1. 启动 Shizuku。要做到**真正免 root**，需要让 Shizuku 通过无线调试启动，使 `shizuku_server` 以 `uid=2000` 运行；如果 Shizuku 是用 root 启动的，它拉起的进程带 root 属性，不算纯免 root。
2. 打开 **andcli App** →「配置向导」或设置页 → **「Shizuku 授权并启动 daemon」**。
3. 系统弹出「要允许 andcli 使用 Shizuku 吗？」→ 允许。权限授予 `com.andcli`。
4. App 通过 `IShizukuService.newProcess` 以 `uid=2000` 启动 daemon，并写入 `/data/local/tmp/andcli/{token,control,start.sh}`（control=`shizuku`）。
5. 之后 Termux CLI 直接可用：

```sh
export PATH=$HOME/bin:$PATH
export ANDCLI_NO_SU=1
andcli info        # {"ok":true,"cmd":"info","uid":2000,...}
```

说明：
- 日常使用 CLI 不需要 Termux 有 rish、root 或 Shizuku；Termux 只读 `/data/local/tmp/andcli/token` 并连接 `127.0.0.1:17891`。
- daemon 挂掉或设备重启后，Termux 在没有 root/rish/adb 时无法自己拉起 daemon：打开 App 再点「Shizuku 授权并启动 daemon」，CLI 即恢复。
- **不要**把 `rish` 放进 `com.andcli` 的私有目录：Android 私有目录按 UID 隔离，Termux 进不去。App 的 Shizuku 模式完全不用 rish。

#### 方式 B — 无线调试通知配对向导（内置 adb，不需要 Termux）

1. 连接 WLAN，开启开发者选项和无线调试。
2. App →「配置向导」→ **「开始配对」**。App 发布带 `RemoteInput`「输入配对码」的高优先级常驻通知，并启动 `NsdManager` mDNS 发现 `_adb-tls-pairing._tcp` / `_adb-tls-connect._tcp`，随后跳到无线调试设置。
3. 在系统「无线调试」里点 **「使用配对码配对设备」**，**保持弹窗打开**。
4. 下拉通知栏，点「输入配对码」在通知里填入 6 位配对码。**不要回到 App 里输入**，否则弹窗关闭、配对码会变。
5. `PairingReceiver` → `PairingService` 调用 APK 内置 arm64 adb（`adb pair` / `adb connect`），写入 `/data/local/tmp/andcli` 并以 `uid=2000` 启动 daemon。配对码错误/过期会保留通知，可重新在通知栏输入。

内置 adb 位于 `jniLibs/arm64-v8a/libadb.so`（含共享库依赖），运行时设置 `LD_LIBRARY_PATH` 为 App 的 nativeLibraryDir。

#### 方式 C — Root / shell / Termux rish / Termux adb

```sh
# root（KernelSU/Magisk）：CLI 通过 su -> su 2000 启动 daemon
andcli start --via root

# CLI 侧 rish（可选；需在 Shizuku 中授权 Termux）
andcli start --via shizuku

# Termux 里安装了 android-tools 并已 pair/connect 无线调试
andcli start --via adb

# 已在 adb shell / rish 内（uid 2000）
ANDCLI_NO_SU=1 andcli start --via shell
```

可选：无 root 导出 CLI 侧 rish（只在想让 Termux 自己启动 daemon 时需要）：
```sh
APK=$(pm path moe.shizuku.privileged.api | head -1 | cut -d: -f2)
unzip -o -j "$APK" assets/rish assets/rish_shizuku.dex -d "$HOME"
chmod 755 ~/rish
chmod 400 ~/rish_shizuku.dex        # Android 14+：app_process 不能加载可写 dex
sed -i 's/"PKG"/"com.termux"/' ~/rish
~/rish -c id                        # 在 Shizuku 中授权 Termux；期望 uid=2000(shell)
```
两个文件必须放在同一目录（Termux 自己的 `$HOME`）；若 `rish` 超时，把 Shizuku 和 Termux 的电池优化设为「无限制」。

### 后台服务空闲关闭与自动重启

- `UiDaemon` 在**连续 120 秒无活动**后自动退出。空闲判定：没有已鉴权客户端请求、没有显示悬浮小窗、没有虚拟屏、没有持有 keep-awake 锁；有悬浮窗/虚拟屏/`keepawake on` 时保持运行。
- `andcli info` 返回 `idle_timeout_ms` 和 `idle_ms`。调试时直接启动 daemon 可用 `--idle-timeout-ms MS` 或环境变量 `ANDCLI_DAEMON_IDLE_MS` 覆盖（`0` 关闭超时）。
- 下次调用 CLI 时，`andcli` 会自动拉起 daemon（`start()`）：按控制模式使用 root / rish / adb；当 `control=shizuku` 时，CLI 先发送带 token 校验的广播 `com.andcli.action.START_DAEMON` 给 `com.andcli`，由 App 用自身的 Shizuku 权限启动 daemon。**Termux 没有 root、没有 rish、没有 Shizuku 也能自动恢复**；首次调用约 1–3 秒，只输出该命令自己的 JSON。
- `OcrService` 按需启动（如 `andcli ocr` 时），连续 **120 秒**无 OCR 请求自动停止；`START_NOT_STICKY`，空闲后通知消失，下次 `ocr` 自动再启动。打开 `MainActivity` 不再自动启动 OCR。
- `PairingService` 配对完成即停止；虚拟屏另有 `--idle-timeout`；请求处理中的耗时等待不会误触发 daemon 空闲退出。

### 验证

```sh
andcli status
andcli info
andcli control
```

daemon 文件：`/data/local/tmp/andcli/token`（鉴权）、`control`（当前模式）、`start.sh`、`daemon.pid`、`daemon.log`、`control_status.json`。

### 控制模式与环境变量

App 设置页和 `andcli settings` 可配置：

- `close_action`：`hide` | `destroy` | `stop_app`
- `control_mode`：`auto` | `root` | `shizuku` | `adb` | `shell`
- 小窗默认参数：`width`（120–1000）、`x`、`y`、`opacity`（30–100）

CLI `auto` 顺序：root → 当前 shell(uid 2000) → Shizuku(`rish`) → 无线 adb(`adb`)。App 保存设置时写 `/data/local/tmp/andcli/control`，CLI 读取该文件（可用环境变量覆盖）。

| 环境变量 | 作用 |
|---|---|
| `ANDCLI_DISPLAY=N` | 默认 display id |
| `ANDCLI_CONTROL=auto\|root\|shizuku\|adb\|shell` | 覆盖 control 文件中的模式 |
| `ANDCLI_NO_SU=1` | 禁止自动流程使用 `su`，走 shell |
| `ANDCLI_ADB` / `ANDCLI_ADB_SERIAL` | 指定 adb 路径 / 序列号 |
| `ANDCLI_USE_DEX=1` | 强制用 `classes.dex` 而非 APK 类路径 |
| `ANDCLI_DEX` | 指定 classes.dex 路径 |

### CLI 命令参考

```text
andcli start | stop | status | info
andcli observe [--max N] [--texts] [--depth N] [--filter S] [--pretty] [--display N]
andcli find <text> [--max N]
andcli tap <x> <y> | tap @eN [--hold MS] [--verify] [--wait-change] [--wait-stable]
andcli tap-text <text> [--display N] [--exact] [--find-timeout MS] [--wait-change] [--wait-stable]
andcli swipe <x1> <y1> <x2> <y2> [--ms MS] [--verify] [--wait-change] [--wait-stable]
andcli key <back|home|recents|enter|tab|delete|esc|up|down|left|right|space|paste|wakeup|sleep|CODE>
andcli text <string> [--ref @eN]
andcli launch <package> [--display N]
andcli wait --change | --text S | --gone S | --idle | --stable [--timeout MS] [--quiet MS] [--samples N] [--interval MS] [--display N]
andcli screenshot [path] [--display N]
andcli sh <cmdline>
andcli clipboard [get] | clipboard set <text> | clipboard clear [--json]
andcli vdisplay create [--width W] [--height H] [--dpi D] [--idle-timeout MS]
andcli vdisplay destroy [id|--all] | andcli vdisplay list
andcli overlay show [--display N] [--x X] [--y Y] [--width W] [--height H]
andcli overlay hide | overlay status
andcli settings [set close_action=hide|destroy|stop_app control_mode=auto|root|shizuku|adb|shell width=300 x=30 y=260 opacity=100]
andcli control | andcli start [--via auto|root|shizuku|adb|shell] | andcli wizard [auto|root|shizuku|adb|shell]
andcli do '<json array>' [--file PATH] [--continue]
andcli keepawake on | off | auto | status
andcli ocr [--display N] [--lang chi_sim+eng] [--psm 6] [--min-conf 30] [--text-only]
andcli stats | bench
```

所有屏幕命令接受 `--display N`（默认 `0` 主屏）。所有命令输出单个 JSON 对象；`ok=false` 时退出码为 1。

### AI 友好行为

- `observe` 返回 `elements`（`ref`、`role`、`text`、`bounds`、`center`、`clickable/editable/scrollable` 等）、`focus`、`windows`、`hash`、`timing`。`@eN` 仅在下一次 `observe` 前有效。
- 语义 `hash` 只包含 `TYPE_APPLICATION` 窗口（状态栏时钟/通知动画不会造成假 `changed`）。
- `wait --change` 在应用窗口 hash 变化时立即返回；持续动画页面才需要 `--quiet`。
- `wait --stable [--timeout 1500] [--quiet 120] [--interval 60] [--samples 2]`：结构 hash 连续稳定且相关无障碍事件静默；返回 `stable/stable_ms/quiet_ms/stable_samples`。
- `tap/swipe/key/tap-text --wait-change` 首次等待 hash 变化；`--wait-stable` 变化后再等稳定；返回 `changed/change_ms/stable/stable_ms`。
- `tap-text` 在 daemon 内循环查找直到文字出现（`--find-timeout` 默认 3000，0 为单次，慢页面可调大），返回 `polls/find_ms/inject_ms`。
- `--verify` 比较操作前后 hash；输入前检查 `display_not_interactive`，避免静默丢事件。
- 文本输入对聚焦可编辑节点用 `ACTION_SET_TEXT`（或 `--ref @eN`），支持中文；ASCII 回退到按键事件，再回退剪贴板粘贴。
- `do` 顺序执行 JSON 数组请求；`--continue` 失败也继续。

### 虚拟屏（后台自动化）

```sh
andcli vdisplay create --width 1080 --height 2400 --dpi 356
# -> {"ok":true,"display":6,...}
andcli launch com.autonavi.minimap --display 6
andcli tap-text 搜索 --display 6 --wait-change
andcli observe --display 6
andcli screenshot ~/tmp/vd.png --display 6
andcli vdisplay destroy 6
```

- 通过 shell 身份调用隐藏 `DisplayManager` 创建虚拟屏（`TRUSTED|OWN_DISPLAY_GROUP|ALWAYS_UNLOCKED|OWN_FOCUS|STEAL_TOP_FOCUS_DISABLED`、windowing mode 1、本地 IME 策略）；帧从 `ImageReader` 缓存。
- App 用 `am start --display N` 启动；读树和输入只作用于该 display。
- 最多 8 个虚拟屏（超出 `too_many_displays`）；`--idle-timeout` 空闲自动销毁；`vdisplay destroy --all` 清理并释放 keep-awake。
- 虚拟屏在后台运行时主屏仍可正常使用。
- 主屏熄屏时用 `keepawake on/auto` 持有 `PARTIAL_WAKE_LOCK`（`andcli:keep`）并给虚拟屏发 `userActivity`；输入前有可交互检查。

### App 虚拟屏管理

设置页 → **虚拟屏管理** 列出当前所有虚拟屏和正在使用的那一个：

- 摘要行：`当前使用：虚拟屏 #N · W×H · DPIdpi · 小窗显示中 / 未显示`
- 每个虚拟屏一行（`#N · W×H · DPIdpi`，附 `小窗显示中` / `暂无画面`）：点击该行设为当前使用；行内按钮 **小窗**（在该虚拟屏上打开悬浮小窗）与 **销毁**
- **新建虚拟屏**：创建 1080×2400 @356dpi 并自动选中；**刷新列表**：重新读取 daemon 状态
- 选中的虚拟屏保存在 App prefs 的 `selected_display`；「悬浮窗控制」里的打开/销毁默认作用于选中虚拟屏；当小窗显示时，其所在虚拟屏自动成为当前使用
- 销毁正在显示小窗的虚拟屏时自动关闭小窗

### 悬浮小窗

App 设置页可配置小窗默认参数和关闭动作：

- 关闭动作：`仅关闭小窗`（hide）/ `销毁虚拟屏`（destroy）/ `停止应用`（stop_app，销毁虚拟屏后 force-stop 该应用）
- 默认宽度（120–1000 px）、左上角 X/Y、不透明度（30–100%）
- `overlay show` 未传参数时使用默认值，并按屏幕范围钳制
- 拖动移动、右下角把手等比缩放、边缘吸附、右上角 `×` 立即关闭（约 200 ms，无等待死锁）
- `overlay status` 返回 `shown/display/has_frame/ticks/opacity/close_action/last_close`
- 画面刷新节流：显示时 200 ms、隐藏时 800 ms；复用单个缩略图 Bitmap/Canvas

```sh
andcli vdisplay create
andcli launch com.miui.home --display 6
andcli overlay show --display 6 --x 40 --y 200 --width 300
andcli overlay status
andcli overlay hide
```

### OCR

```sh
andcli ocr --display 6 --text-only
andcli ocr --display 6 --lang chi_sim+eng --psm 6 --min-conf 30
```

- 主引擎：APK 内 ML Kit Text Recognition v2 中文 + 拉丁（`OcrService`，前台服务监听 `127.0.0.1:17892`）；daemon 转发截图，服务未运行时可自动启动。
- 回退：Termux `tesseract`（需 `pkg install tesseract` 和 `chi_sim.traineddata`），解析 TSV 为 text/bounds/center/conf。
- 典型耗时：ML Kit 约 0.3–0.5 s；Tesseract 约 0.5–4 s。

### APK 内命令入口

**ContentProvider：**
```sh
content call --uri content://com.andcli/exec --method exec \
  --arg '{"cmd":"observe","display":6}'
content call --uri content://com.andcli/exec --method text --arg '充电桩'
```
返回 Bundle 字段 `result`（JSON）和 `ok`。

**`app_process` 直接调用 APK 内 CLI：**
```sh
APK=$(pm path com.andcli | cut -d: -f2)
CLASSPATH=$APK app_process /system/bin com.andcli.CliMain observe --display 6
CLASSPATH=$APK app_process /system/bin com.andcli.CliMain tap @e12 --display 6 --verify
```
支持 `observe find tap swipe key text launch wait screenshot ocr vdisplay overlay keepawake info stats sh exec '<json>' ping`；`ok=false` 退出码 1。

### 权限、安全与限制

- **不需要无障碍服务，也不需要 App 悬浮窗权限**：daemon 以 `uid=2000`（`u:r:shell:s0`）运行，具备 `UiAutomation`、输入注入和悬浮窗能力；`com.andcli` App 不需要打开系统无障碍开关，也不需要 `SYSTEM_ALERT_WINDOW`。
- App manifest 权限：`INTERNET`、`FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_SPECIAL_USE`、`POST_NOTIFICATIONS`、`ACCESS_WIFI_STATE`、`CHANGE_WIFI_MULTICAST_STATE`、`ACCESS_NETWORK_STATE`；`ShizukuProvider` + `<queries>` 查询 `moe.shizuku.privileged.api`。
- daemon 需要 `/data/local/tmp/andcli/token` 的 32 位 hex token；`CommandProvider` 仅允许 UID 0 / 2000 / 自身并校验调用方。导出的 `DaemonStartReceiver`（`com.andcli.action.START_DAEMON`）只接受当前 token，且仅当控制模式为 `shizuku` 时生效，用于让已授权的 App 重新启动 daemon。
- 多用户/空间（`user 10`、壶中界等）：包按用户隔离；主空间安装的 Shizuku 在另一个空间不可见。App 检测会显示当前 `user N`。
- 无线调试需要连接 WLAN；在通知栏输入配对码时保持系统配对弹窗打开，不要返回 App。
- 主屏自动化仍受锁屏限制；后台/锁屏场景用虚拟屏。
- 不要把 IceBox 等残留输入通道的应用留在虚拟屏上（会阻塞全局触摸）。恢复：force-stop 对应包、`vdisplay destroy --all`、`overlay hide`，必要时重启 daemon。
- 如果 Shizuku 服务由 root 启动，通过它拉起的进程带 root 属性，不是真免 root；请确认 `shizuku_server` 为 `uid=2000`、`u:r:shell:s0`。
- 该 Android 14 设备没有 `IPowerManager.wakeUpWithDisplayId`；整机进入 Dozing 后需点亮主屏或使用 keep-awake。

### 近期更新

- **v0.17.11** — 新增剪贴板命令：`andcli clipboard [get]`、`clipboard set <text>`、`clipboard clear`（daemon 直接调用剪贴板 binder，使用拥有 `READ_CLIPBOARD_IN_BACKGROUND` 权限的 `com.android.shell` 包名；锁屏状态下按 Android 规则返回空）；`andcli start` 在本地 `classes.dex` 比已安装 APK 更新时优先使用它。
- **v0.17.10** — App 新增「虚拟屏管理」卡片：列出所有虚拟屏并显示当前使用/小窗状态，支持选中、行内打开小窗/销毁、新建虚拟屏和刷新；悬浮窗控制使用选中虚拟屏；销毁带小窗的虚拟屏自动关闭小窗。
- **v0.17.9** — 状态卡改成更直白的文案（当前模式 / 后台服务 / 可用性 / WLAN）；点选模式单选框即立即保存并切换，状态卡实时更新，无需先点保存；检测移除慢速沙箱子进程探测，更新更快。
- **v0.17.8** — 修复 App 切换控制模式：保存时向 uid 2000 daemon 发送 `settings_set` 并写 `/data/local/tmp/andcli/control`，daemon 离线时回退 Shizuku shell 写入；选择 Root / Shizuku / ADB / Shell 后真正生效，下次 CLI 启动即按新模式运行。
- **v0.17.7** — 后台服务空闲关闭：daemon 120 秒无活动自动退出（无悬浮窗/虚拟屏/keepawake 时），OcrService 120 秒空闲停止；下次 CLI 调用自动重启（含 control=shizuku 时通过 token 校验广播唤醒 App 用 Shizuku 启动）；OCR 直接自动启动服务。
- **v0.17.6** — Material 3 设置页与配置向导（卡片、胶囊按钮、精简状态卡、检测弹窗摘要化、外观 2×2 输入框）。
- **v0.17.5** — App 集成真实 Shizuku SDK（`ShizukuProvider`、`IShizukuService.newProcess`），App 授权后直接以 uid 2000 启动 daemon；修复 newProcess 环境继承；不需要 rish。
- **v0.17.4 / v0.17.3** — Shizuku 包可见性修复（`<queries>`）、版本号与 rish 状态、多空间提示。
- **v0.17.1 / v0.17.2** — 通知栏 `RemoteInput` 无线调试配对、内置 arm64 adb、mDNS 端口发现；环境检测状态卡与结果弹窗。
