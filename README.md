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
andcli tap <x> <y> | @eN [--hold MS] [--verify]
andcli swipe <x1> <y1> <x2> <y2> [--ms MS] [--verify]
andcli key <back|home|recents|enter|tab|delete|esc|up|down|left|right|space|paste|wakeup|sleep|CODE> [--verify]
andcli text <string> [--ref @eN]
andcli launch <package> [--display N]
andcli wait --change | --text S | --gone S | --idle [--timeout MS] [--quiet MS] [--display N]
andcli screenshot [path] [--display N]
andcli sh <cmdline>
andcli vdisplay create [--width W] [--height H] [--dpi D]
andcli vdisplay destroy <id>
andcli vdisplay list
andcli overlay show [--display N] [--x X] [--y Y] [--width W] [--height H]
andcli overlay hide
andcli overlay status
andcli settings
andcli keepawake on | off | auto | status
andcli ocr [--display N] [--lang chi_sim+eng] [--psm 6] [--min-conf 30] [--text-only]
andcli stats
andcli bench
```

All screen commands accept `--display N` (or env `ANDCLI_DISPLAY`); default `0` = main screen.

## Virtual display (background automation)

```sh
andcli vdisplay create --width 1080 --height 2400 --dpi 356
# -> {"ok":true,"display":6,...}
andcli launch com.autonavi.minimap --display 6
andcli wait --text 充电站 --display 6 --timeout 10000
andcli observe --display 6
andcli tap @e22 --display 6
andcli screenshot /sdcard/Download/vd.png --display 6
andcli vdisplay destroy 6
```

- Created via shell helper (`DisplayManager` bound to shell context, hidden virtual-display flags, fullscreen windowing mode, local IME policy).
- Frames are read from an `ImageReader` (throttled bitmap cache), so `screenshot --display N` works without touching the main screen.
- App is launched with `am start --display N`; tree reads and input injection target that display only.
- Main screen stays usable while the app runs on the virtual display.

## Floating preview overlay

打开 andcli App 可以设置小窗行为（保存后下一次 overlay show / 点击小窗 × 生效）：

- **关闭小窗时的动作**：`仅关闭小窗`（虚拟屏应用继续运行）/ `关闭小窗并销毁虚拟屏` / `关闭小窗并停止应用`（销毁虚拟屏并 force-stop 当前虚拟屏上的应用）
- **默认宽度**（120–1000 px）、**默认位置 X/Y**、**不透明度**（30–100%）
- `overlay show` 未传对应参数时自动使用这些默认值；`andcli settings` 可查看当前生效配置
- 点击小窗右上角 `×` 立即关闭（修复了此前同线程等待造成的约 5 秒延迟）

```sh
andcli vdisplay create
andcli launch com.autonavi.minimap --display 6
andcli overlay show --display 6 --x 40 --y 200 --width 270
andcli overlay status
andcli overlay hide
```

- Adds a draggable `TYPE_APPLICATION_OVERLAY` window on the main screen showing the live virtual display (updated every 250 ms).
- Default size is 270 px wide, aspect ratio follows the virtual display; `--x/--y` set the top-left corner.
- Top-right `×` closes the overlay; dragging moves it.
- `overlay show` without `--display` uses the most recently created virtual display.
- `overlay hide` removes the window; `overlay status` reports `shown`, `display`, `has_frame`, `ticks`, position and size.

## Resource limits and optimizations

- **Frame buffers are reused**: `ImageReader` frames are converted into a single preallocated `Bitmap` + `int[]` buffer (no per-frame allocation); conversion is throttled to 200 ms while the overlay is visible and 800 ms otherwise.
- **Overlay thumbnails are reused**: one thumbnail `Bitmap` + `Canvas` per overlay (no per-tick `createScaledBitmap`).
- **Virtual display cap**: max 8 (`too_many_displays` beyond that).
- **Idle timeout**: `vdisplay create --idle-timeout MS` auto-destroys the display when unused (observe/tap/swipe/key/text/launch/screenshot/overlay touch it); reaper runs every 10 s.
- **`vdisplay destroy --all`** destroys all displays and releases the keep-awake lock.
- **Event-driven `wait`**: `--change/--text/--gone` only re-read the tree when accessibility events arrive (plus a 250–300 ms fallback), not on every 60 ms poll. `--change` now returns as soon as the app-window hash changes (pass `--quiet MS` only if you really need event silence; constant-animation pages no longer time out).
- **Semantic hash**: tree hashes only include `TYPE_APPLICATION` windows, so status-bar clock/notifications/animations don't produce false `changed:true`.
- **`tap --wait-change` / `tap-text <text> --wait-change`**: captures the hash before the action and polls until it changes (timeout configurable), returning `changed` and `wait_ms`.
- **`tap-text` loops until found**: `tap-text <text> [--find-timeout 3000] [--exact] [--display N]` re-reads the tree in one daemon call until a matching element appears (wakes on relevant accessibility events, 150 ms fallback poll), then taps its center from that same snapshot; returns `polls`, `find_ms`, `inject_ms`. On timeout returns `text_not_found` with `polls`/`elapsed_ms`/`hint`. Use `--find-timeout 0` for single-shot, `--find-timeout 10000` for slow pages; combine with `--wait-change` or `--wait-stable`.
- **Fast stability detection**:
  - `wait --stable [--timeout 1500] [--quiet 120] [--interval 60] [--samples 2]` waits until the app-window tree hash stays unchanged for `samples` consecutive samples and relevant accessibility events (excluding SystemUI/notifications) have been quiet for `quiet` ms; if events keep flowing (video/live), it still accepts after `samples+1` unchanged samples.
  - `tap/swipe/key/tap-text --wait-stable` first waits for the first change (up to `--change-timeout 600`), then runs stability detection; returns `changed`, `change_ms`, `stable`, `stable_ms`, `quiet_ms`, `stable_samples`.
  - No fixed sleeps needed: typical UI pages settle in ~150–400 ms.
- **`--verify`** on tap/swipe/key compares the tree hash before/after and returns `changed: true/false` (helps catch dropped injections while the display is non-interactive).
- **Input guard**: before injecting, the daemon checks `isDisplayInteractive(displayId)` and fails with `display_not_interactive` instead of silently losing input.
- **Text fallback**: `ACTION_SET_TEXT` → ASCII key events → clipboard paste (Ctrl+A / Ctrl+V).
- **`stats`** shows daemon memory, keepawake, overlay and virtual displays.
- Crash handler logs uncaught exceptions to `daemon.log`; `stop` cleans up displays/overlay/keep-awake.

## Bundled APK: daemon + ML Kit OCR

The repository now builds a single Android APK (`app-debug.apk`, published as `andcli.apk`) that contains:

- `com.andcli.UiDaemon` — the shell-side automation daemon (tree read, input injection, virtual display, overlay, keep-awake), launchable with `CLASSPATH=<base.apk> app_process /system/bin com.andcli.UiDaemon`.
- `com.andcli.OcrService` — a foreground service running **ML Kit Text Recognition v2 Chinese + Latin** (same engines as Mika, bundled on-device) and listening on `127.0.0.1:17892`.
- `com.andcli.MainActivity` — starts the OCR service and shows its status.

Install and use:

```sh
su -c 'pm install -r andcli.apk'
andcli start          # if com.andcli is installed, the daemon runs directly from the APK classes.dex
andcli ocr --display 6
```

`andcli ocr` sends a screenshot to the daemon, which forwards the JPEG to `127.0.0.1:17892`; if the OCR service is not running the daemon starts `com.andcli/.MainActivity` automatically. `--text-only` still works; tesseract is kept as a fallback if ML Kit is unavailable.

## In-APK command entry (no Termux CLI required)

Once the APK is installed and the daemon is running (`andcli start` or `app_process` as uid 2000), commands can be sent directly from shell/ADB:

### 1. ContentProvider (`content call`)

```sh
content call --uri content://com.andcli/exec --method exec \
  --arg '{"cmd":"observe","display":6}'

# shorthand: method = command, arg = JSON params or plain string for text/key/launch
content call --uri content://com.andcli/exec --method text --arg '充电桩'
content call --uri content://com.andcli/exec --method observe --arg '{"display":6}'
```

Result is returned in the Bundle field `result` (JSON string) plus boolean `ok`.

### 2. Native CLI class inside the APK (`app_process`)

```sh
APK=$(pm path com.andcli | cut -d: -f2)
CLASSPATH=$APK app_process /system/bin com.andcli.CliMain observe --display 6
CLASSPATH=$APK app_process /system/bin com.andcli.CliMain tap @e12 --display 6 --verify
CLASSPATH=$APK app_process /system/bin com.andcli.CliMain ocr --display 6 --text-only
```

Supports: `observe find tap swipe key text launch wait screenshot ocr vdisplay overlay keepawake info stats sh exec '<json>' ping`.
It talks to the same daemon on `127.0.0.1:17891`; exit code is 1 when `ok=false`.

## OCR fallback (tesseract)

```sh
andcli ocr --display 6 --lang chi_sim+eng --psm 6 --min-conf 40
andcli ocr --display 6 --text-only
```

- Takes a screenshot through the daemon (main screen or virtual display), then runs Termux `tesseract` on the device and parses TSV output into lines with `text`, `conf`, `bounds`, `center`.
- Use the returned `center` coordinates with `andcli tap <x> <y> --display N`.
- Requires `pkg install tesseract` and `chi_sim.traineddata` in `$PREFIX/share/tessdata/` (download from `tesseract-ocr/tessdata_fast`).
- Typical latency: ~0.5–4 s per full-screen 1080×2400 image (depends on content/PSM); use it as a fallback when the accessibility tree lacks text (WebView, canvas, Flutter, games, FLAG_SECURE pages with screenshots).
- Other OCR options: ML Kit bundled Chinese/Latin (best speed/accuracy, but needs an APK/Android context + native libs, Mika's approach), PaddleOCR/RapidOCR ONNX (good Chinese accuracy, heavier runtime), cloud/vision LLM (network + cost).

## Lock screen / screen off behavior

### `keepawake` (prevent system sleep when screen is off)

```sh
andcli keepawake status   # {"mode":"auto","held":true,"vdisplays":1}
andcli keepawake on       # always hold a PARTIAL_WAKE_LOCK
andcli keepawake off      # release it (allow normal sleep)
andcli keepawake auto     # default: hold while any virtual display exists
```

- `auto` (default) acquires `PARTIAL_WAKE_LOCK` (`andcli:keep`, uid 2000) whenever at least one virtual display exists, and releases it when the last virtual display is destroyed.
- With the lock held, pressing power turns the panel off (`screenState=SCREEN_STATE_OFF`) but the system stays `mWakefulness=Awake`, the virtual display group stays interactive, and `tap` / `key` / `swipe` on the virtual display still work.
- Use `keepawake off` if you want the device to sleep normally; `keepawake on` forces it on even without a virtual display.
- Battery cost: a partial wake lock keeps the CPU from suspending while held.



- Virtual displays are kept awake with a per-display `IPowerManager.userActivity(displayId, uptime, EVENT_TOUCH, 0)` pulse every 4 s (Mika `DisplayAwake` approach), started on `vdisplay create` and stopped on destroy.
- Before injecting input or launching an app on a virtual display, the daemon checks whether the main screen is interactive and waits ~500 ms after a per-display wake if available.
- On this Android 14 device `IPowerManager` has no `wakeUpWithDisplayId`; only `wakeUp/4` (which lights the main screen) exists, so it is not used.
- Verified with the keyguard showing (`isKeyguardShowing=true`, screen awake): `observe` / `tap` / `key` / `wait` / `screenshot` on the virtual display all work; the main screen (`--display 0`) only sees the keyguard.
- If the device fully enters Dozing (screen off), Android 14 has no way to wake only the virtual display group; input may be dropped until the main screen wakes. On Android 16+ the daemon will use `wakeUpWithDisplayId` automatically if the device exposes it.
- For main-display automation (`--display 0`), the keyguard blocks app interaction as usual; use a virtual display for lock-screen/background work.

All commands print a single JSON object; exit code 1 when `ok=false`.

## Notes

- `observe` returns `elements` with `ref`, `role`, `text`, `bounds`, `center`, flags (`clickable/editable/scrollable/...`), plus `focus`, `windows`, `hash`, and `timing` (`total_ms/windows_ms/tree_ms/serialize_ms`).
- `tap @eN` resolves against the last `observe` snapshot.
- `text` uses `ACTION_SET_TEXT` on the focused editable node (or `--ref @eN`), so Chinese/CJK works without an IME; ASCII falls back to injected key events.
- Requires Android 10+ (API 29+) and shell uid 2000. On rooted devices the CLI starts the daemon with `su -c 'su 2000 -c ...'`.

## v0.14.0 additions

- App settings also include a **小窗控制** panel: daemon status, open / close overlay, destroy virtual display, refresh
- `andcli settings set close_action=hide|destroy|stop_app width=300 x=30 y=260 opacity=100`
- `overlay reload` / `overlay_reload` applies opacity + close action to the currently shown overlay live
- `overlay status` now returns `opacity`, `close_action`, `last_close`
- Overlay touch: drag to move, bottom-right handle to resize (aspect kept), edges snap, top-right `×` closes instantly
- `observe --depth N --filter TEXT`; daemon launch returns `app_disabled` for frozen packages
- Daemon requires token in `/data/local/tmp/andcli/token`; provider is restricted to shell/root/self
- Window shutdown hook cleans up overlays/virtual displays on normal daemon exit
- `andcli do '<json array>'` / `--file` runs a batch of daemon requests; `ANDCLI_NO_SU=1` (or running as uid 2000) skips `su` for shell/adb launches

## Control modes (root / rootless)

App 设置页和 `andcli settings` 都可以配置 `control_mode`：

- `auto`（默认）：root 可用则走 root；否则依次尝试 Shizuku（`rish`）、无线 ADB（`adb`）、当前 shell
- `root`：`su -> uid 2000` 启动 daemon
- `shizuku`：通过 `rish -c ...` 以 shell 身份启动（免 root；需安装 Shizuku 并把 `rish` 放到 `~/rish`/PATH）
- `adb`：通过 `adb shell ...` 以 shell 身份启动（免 root；需 Termux 安装 android-tools 并 `adb pair/connect`）
- `shell`：当前已是 uid 2000（adb shell/rish 内）时直接启动

App 保存设置时会写 `/data/local/tmp/andcli/control`；CLI 启动前读取该文件（或 `ANDCLI_CONTROL=...` 覆盖）。查看检测结果：

```sh
andcli control
andcli start --via auto|root|shizuku|adb|shell
```
- App 的「免 Root 控制方式」区域带**检测环境**与**配置向导**：检测 App uid、su 路径、Shizuku 安装/rish 常见路径、无线调试开关、control 文件、daemon 状态；向导提供 Root/Shizuku/无线 ADB/shell 的分步命令并可一键复制；`andcli wizard [mode]` 输出同样向导，`andcli control` 返回 `hints/recommended`。

## v0.17.1: in-app wireless-debugging wizard (notification pairing, no Termux needed)

App 的「配置向导」打开 **WizardActivity**，整个配对流程在 App 和系统通知栏里完成：

1. 开发者选项：显示开关状态，按钮直接打开「关于手机」/「开发者选项」
2. 无线调试：显示 `adb_wifi_enabled` 状态，按钮直接跳到开发者选项并高亮「无线调试」（或打开 WLAN 设置）
3. 通知栏输入配对码（仿 Mika，**不要在 App 里输入配对码**，否则离开系统配对弹窗后配对码会变）：
   - 点「开始配对并打开无线调试」：请求通知权限、发布带 `RemoteInput`「输入配对码」动作的高优先级常驻通知、启动 mDNS（`_adb-tls-pairing._tcp` / `_adb-tls-connect._tcp`）自动发现端口，然后跳到开发者选项
   - 在「无线调试」里点「使用配对码配对设备」，**保持弹窗开着**
   - 下拉通知栏，点「输入配对码」，在通知里填入系统显示的 6 位配对码（`PairingReceiver` 接收 `RemoteInput` 结果，`PairingService` 前台服务执行配对）
   - `adb pair` 失败（配对码错/过期）会保留通知并允许再次在通知栏输入；配对成功后自动等待 mDNS 发现连接端口，执行 `adb connect`，通过 `adb shell` 写入 token/start.sh 并以 shell(uid 2000) 启动 daemon，最后把 `control_mode` 设为 `adb`
   - 所有 adb 调用使用 APK 内置的 arm64 adb（`jniLibs/arm64-v8a/libadb.so` 及依赖）

前置条件：手机需连接 WLAN 才能开启无线调试；配对时保持系统「使用配对码配对设备」弹窗开启。可随时点「停止配对」清除通知并停止发现。

## v0.17.2: 设置页环境检测卡片与结果弹窗

- 设置页顶部新增「当前状态」卡片：当前选择/已保存模式、control 文件与实际生效模式、daemon 在线状态（pid/uid）、可用性结论、无线调试/WLAN/开发者选项状态、检测时间
- 点「检测环境」立即刷新并弹出「环境检测结果」对话框（支持复制）；App 侧直接 ping daemon 并解析 `info`，不再用字符串匹配 `ok:true`，同时带进程超时防止卡死
- 可用性明确区分：daemon 在线可直接 CLI 调用；离线时按 adb/root/shizuku/shell/auto 给出具体原因与下一步

## v0.17.3: 修复 Shizuku 已安装却显示未安装

- Android 11+ 包可见性限制导致 `getPackageInfo("moe.shizuku.privileged.api")` 永远抛 NameNotFoundException；manifest 增加 `<queries><package android:name="moe.shizuku.privileged.api" /></queries>`
- 环境检测显示 Shizuku 版本号（如 v13.6.0.r1086.2650830c），并补充常见 rish 路径（含 Shizuku Android/data 目录）；未找到 rish 时提示在 Shizuku 的「在终端应用中使用 Shizuku」中导出并放到 `~/rish`，用 `~/rish -c id` 验证

## v0.17.4: Shizuku 状态置顶 + rish 路径合并 CLI 检测 + 当前空间说明

- 顶部状态卡片增加 Shizuku App 安装状态/版本、rish 路径（App 可见路径或 CLI 检测到 ~/rish）、Shizuku 模式可用性结论
- 区分“App 已安装”和“rish 已导出”：装了 Shizuku 但没 rish 时显示暂不可启动及导出方法
- 检测显示当前用户/空间（user N），多空间下提示当前空间未安装 Shizuku，避免主空间已安装但当前空间看不见
- 无需 root 导出 rish：直接从 `pm path moe.shizuku.privileged.api` 的 APK 里 `unzip -j ... assets/rish assets/rish_shizuku.dex -d ~`，改 `RISH_APPLICATION_ID=com.termux`，`chmod 400 ~/rish_shizuku.dex`

## v0.17.5: 真正的 App 侧 Shizuku（权限给 andcli，不再依赖 rish/私有目录）

- App 集成 Shizuku SDK（`dev.rikka.shizuku:api/provider 13.1.5` + `ShizukuProvider`），App 自己作为 Shizuku 客户端
- 设置页新增「Shizuku 授权并启动 daemon（App 直接调用）」按钮：运行时弹「要允许 andcli 使用 Shizuku 吗？」，授权后通过 `IShizukuService.newProcess` 以 shell 启动 daemon；不再需要 rish，也不需要把文件复制到任何 App 私有目录
- 状态卡显示 Shizuku 服务版本、本 App 授权状态、Shizuku 模式可用性；Termux 的 rish 仅作为 CLI 可选启动路径单独显示
- 修复 Shizuku newProcess 环境：环境参数传 null 继承服务器完整环境（否则子进程启动后立即退出）
- 实测（Shizuku 服务由 shell uid 2000 启动，模拟无线调试无 root）：App 授权后用 Shizuku 启动 daemon，daemon `uid=2000`、`u:r:shell:s0`、`ppid=1` 常驻；CLI `ANDCLI_NO_SU=1 ANDCLI_CONTROL=shizuku` 完成 info / vdisplay / launch / observe / screenshot / tap-text

## v0.17.6: Material 3 设置页与连接向导（减文字、卡片化）

- 引入 `com.google.android.material:material 1.12.0` 与 `Theme.Material3.Light.NoActionBar`（自定义主题 `Theme.Andcli`），设置页/连接向导改为 MD3 卡片、胶囊按钮、圆角输入框、统一配色 `#F7F8FC` / `#0B57D0`
- 设置页顶部「当前状态」卡片压缩为 5 行关键状态；检测结果弹窗只展示摘要+关键字段，完整检测信息通过「复制全部」获取
- 控制方式/关闭动作选项缩短为一句话；小窗外观改为 2×2 输入框；详细检测文本不再堆在主页
- 连接向导改为 Shizuku / 无线调试 / 开发者选项三张卡片，步骤压缩为 3 行；增加「Shizuku 授权并启动 daemon」一键按钮
