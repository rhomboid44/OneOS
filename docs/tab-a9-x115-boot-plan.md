# Galaxy Tab A9 LTE (`SM-X115`) — Boot-Only Runbook & Checklist

This document is a structured, hands-on bring-up plan and diagnostic checklist for getting a OneOS guest system to boot on a **Samsung Galaxy Tab A9 LTE (`SM-X115`)** running **One UI 8.0 or 8.5 (Android 16, SDK 36)** on **MediaTek Helio G99 (`MT6789`, Mali-G57 MC2)** with **KernelSU** root.

Scope: **boot-only** via `adb shell` or Termux as root — no flashing, no bootloader/recovery instructions, no rooting steps, and no automated bypass wrapper script. Every touchpoint that can affect One UI's own data or lock state is called out explicitly before any destructive or zygote-stopping command.

---

## 1. Why OxygenOS 16 (`oxygen16`) — Not Galaxy A07's HyperOS — Is the Primary Target

Although the **Galaxy A07 (`SM-A075`)** shares the exact same MediaTek Helio G99 (`MT6789`) SoC, **do not copy the A07's HyperOS overlay set onto a One UI 8 tablet**:

| Dimension | Galaxy A07 (`SM-A075`) Reference | Galaxy Tab A9 (`SM-X115`) Target |
|---|---|---|
| **Host One UI / SDK** | One UI 9.0 (Android 17, **SDK 37**) | One UI 8.0 / 8.5 (Android 16, **SDK 36**) |
| **Host `installd` ABI** | One UI 9.0 table (`host_installd.txt`) | One UI 8.0 (`9cd35614…`) or One UI 8.5 (`a7c17883…`) |
| **Native guest image** | HyperOS 4 / ColorOS 17 / Infinity-X (all SDK 37) | **OxygenOS 16 (`oxygenos16-cph2745`, SDK 36)** |
| **Package set** | `hyper-hk` / `hyper-f8u` (SDK 37) | **`oxygen16`** (native SDK 36) |
| **Cross-SDK fallback** | N/A | **`oneui95-a16`** (One UI 9.5 on One UI 8) |
| **Form factor & display** | Bar phone (`ONEOS_GUEST_FORM=phone`) | Tablet (`ONEOS_GUEST_FORM=tablet`, 8.7" 800×1340, landscape/portrait `installOrientation`) |

Key architectural reasons:
1. **SDK & APEX ABI alignment**: HyperOS 4 (`hyperos4-hongkong` / `hyperos4-lhasa`) is built for Android 17 (SDK 37). Running an SDK 37 guest image on an SDK 36 host causes `libandroid.so` symbol mismatches, mismatched `IInstalld` binder transaction codes, and host APEX incompatibilities unless every missing A17 module is bundled (which only the `*-a16` sets carry).
2. **Existing Helio G99 + One UI 8 precedent**: `oxygenos16-cph2745` (`oxygen16`) is OneOS's native Android 16 system already assigned to Helio G99 (`MT6789`) One UI 8 phones (`SM-A245` / `a24`, `SM-A155` / `a15`), uses ARMv8.2-safe binaries (no required SVE/SME), and already ships the Mali/MediaTek RenderEngine fix (`guest_props.sh`).
3. **Tab A9 Wi-Fi (`SM-X110`) `installd` table is already known**: OneOS's `InstalldTable.kt` already carries the One UI 8.0 table (`BP2A.250605.031`, explicitly verified on `Tab X110` and S22 Ultra) and the One UI 8.5 table.

### Verified `oxygenos16-cph2745` Image & Guard Hashes
- **Image ID**: `oxygenos16-cph2745` (build `BP2A.250605.015`, SDK 36)
- **Compressed archive**: `OneOS_OxygenOS16_CPH2745.img.gz`
  - Size: `6,169,117,525` bytes
  - SHA-256: `21e9b1fe37adb0ce4820610f017cdcce6373457c435aa242262b2e4ed214c5f0`
- **Unpacked raw image (`/data/local/tmp/oneos/system.raw`)**:
  - Size: `12,273,344,512` bytes
  - SHA-256: `dafbb026f97692b7d59b8f4ae2f46773e88e0d5bf0e1fee46b3636ff56b06e90`
- **Guard hashes (`app-android/packages/oxygen16.guards.txt`)**:
  - `services_patched.jar`: `a5da6a9d3ad25f8b8c658a9a946360224ba802b432cd65db89186c978b967296`
  - `oplus-services_patched.jar`: `5d9f4c969cc853b083c15725719e5b357b5a9639692059ea324493cfe8b2c245`
  - `vold_patched`: `cfc3fe52b958e0f327e4f9e2c8f577802ce8dcb23f98e6caf12f8ad89193d0d9`
  - `service.incremental_patched.so`: `2d34f05164d9c7cd6294f945bfaf6e6d6224479f8c91190d30e71382226f7293`

---

## 2. Explicit One UI Data & Lock-State Hazard Callouts (STOP & CHECK FIRST)

Before running **any** command that starts `oneos_switch.sh`, stop and verify each of the five host-touching hazards below:

1. **STOP #1 — Screen Lock / Credential Encryption (CE) & Gatekeeper/Weaver**:
   - One UI's Screen Lock (PIN, Pattern, Password, Biometrics) binds `/data` CE keys to Weaver/Gatekeeper slots. While OneOS patches the guest's `services_patched.jar` with `weaver`, `biometric`, `gatekeeper`, `pdb`, and `wipesecrets` guards, **OneOS refuses to switch with a screen lock set** because any unguarded Gatekeeper/Weaver call or lock-state mutation can lock you out of One UI or force a factory reset on reboot.
   - **Mandatory action**: Go to **Settings → Lock screen and AOD → Screen lock type → None (or Swipe)** before Stage 2. Back up any critical One UI data off-device first.
2. **STOP #2 — Host Persistent Properties (`persist.*`)**:
   - `guest_props.sh` snapshots and overrides host `persist.*` properties (including display/renderengine/radio/orientation properties) into `$STAGE/persist_props.snapshot` during a session and restores them on return (`guest_props.sh recover`).
   - If the tablet hard-reboots mid-session before `return_to_oneui.sh` runs, **run `sh /data/local/tmp/oneos/guest_props.sh recover` as root on the next One UI boot** before retrying or changing settings.
3. **STOP #3 — Host `/data` Bridges & KernelSU Mount Namespace**:
   - `bridges.sh` bind-mounts a small set of host `/data` subdirectories (e.g., `/data/misc/wifi`, `/data/vendor`, `/data/misc/bluetooth`, etc.) into the guest container inside **PID 1's mount namespace**.
   - **NEVER run `umount` directly via Android's `toybox umount`** on bridge or stage mounts: toybox can detach shared host subtrees or leave `/data` inconsistent. Always use `return_to_oneui.sh` (or reboot cleanly) and verify KernelSU's global mount namespace (`nsenter -t 1 -m`) when launching manually.
   - Keep **`ONEOS_SHARE_FILES=0`** during boot testing so One UI's `/sdcard/DCIM`, `Download`, `Pictures`, etc. are never mounted into the guest.
4. **STOP #4 — `guards.txt` & `vold_patched` (`gvld`) Mandatory Gate**:
   - Never run `oneos_switch.sh` without a verified `guards.txt` and `vold_patched` (renamed binder service `gvld`) from the `oxygen16` set. Without `vold_patched` + `services_patched.jar` storage guards, the guest's `StorageManagerService` talks directly to **host `vold`**, which can try to reformat, adopt, or unmount One UI's real `/data` or adoptable storage.
   - `oneos_switch.sh` has a built-in preflight that refuses to proceed if `guards.txt` hashes do not match the staged files or if required guard comments (`storage`, `installd`, `power`, `sysrq`, `weaver`, `biometric`, `gatekeeper`, `pdb`, `apexd`, `appid15000`, `nousers`, `nativeservices`, `wipesecrets`, `ksuappid`) are missing. **Never comment out or bypass that preflight.**
5. **STOP #5 — Samsung `installd` Interface Table (`host_installd.table`)**:
   - The guest's `system_server` talks to **One UI's running `installd`** daemon over Binder. Because Samsung adds proprietary methods to `IInstalld.aidl`, a mismatched transaction-code table causes `system_server` to invoke the wrong `installd` method (potentially passing corrupted arguments to destructive `installd` verbs like `destroyAppData` / `rmPackageDir`).
   - **Never run without first verifying your tablet's `host_installd.table` SHA-256** in Stage 0 below.

---

## 3. Running OneOS Probe Standalone (No App Allowlist Needed)

OneOS's read-only diagnostic collector (`probe.sh` + `commands.list`) has **zero device allowlist gating** and writes nothing to One UI. Run it first to capture real hardware, `installd`, `vold`, SELinux, and display stack data from your `SM-X115`.

### 3.1 Push & Run Standalone Probe via ADB
From a PC connected via ADB (from the repo root):

```bash
adb push app-android/app/src/main/assets/probe/probe.sh /data/local/tmp/probe.sh
adb push app-android/app/src/main/assets/probe/commands.list /data/local/tmp/commands.list
adb shell "su -c 'mkdir -p /data/local/tmp/probe_out && sh /data/local/tmp/probe.sh /data/local/tmp/commands.list /data/local/tmp/probe_out'"
adb pull /data/local/tmp/probe_out ./x115_probe_out
```

*(If using Termux directly on the tablet without a PC, copy `probe.sh` and `commands.list` into `/data/local/tmp/` and run the same `su -c` line.)*

### 3.2 Derive & Verify Your Exact `host_installd.table`
Extract the `IInstalld` transaction table directly from your tablet's live `/system/framework/services.jar`:

```bash
# On PC (requires python3 / smali or dex parser per scripts/host-installd-table.sh):
bash scripts/host-installd-table.sh > x115_host_installd.table
sha256sum x115_host_installd.table
```

Compare your SHA-256 against OneOS's known Android 16 (SDK 36) accepted tables (`InstalldTable.kt`):
- **One UI 8.0 (`BP2A.250605.031`, verified on Tab A9 Wi-Fi `SM-X110`)**:
  `9cd356141db2861d0e3858b923cbd1baf9dc1473e62c9dac4e655379abd09b21`
- **One UI 8.5 (Android 16)**:
  `a7c17883707d9b0b85e3f75f6d83cb4522ba1d120026d29308b69da968945977`

- **If your hash matches either value**: `oxygen16`'s prebuilt `services_patched.jar` matches your host `installd` ABI — safe to proceed.
- **If your hash differs**: **STOP.** Diff `x115_host_installd.table` against `switcher/patches/host_installd_a16.txt` before attempting Stage 2; you will need to regenerate `services_patched.jar` via `scripts/make-overlays.sh` against your tablet's `host_installd.table`.

### 3.3 Probe Data Checklist to Inspect Immediately
Check these values from `x115_probe_out`:
- `ro.product.model` (confirm `SM-X115` / `SM-X115B` / etc.)
- `ro.product.device` (confirm `gta9`; note if vendor uses a different codename)
- `ro.soc.model` / `ro.board.platform` (confirmed: `MT8781V/CA` / `mt6789`)
- `ro.build.version.sdk` (`36`) & `ro.build.version.oneui` (`80000` or `80500`)
- `ro.surface_flinger.primary_display_orientation` (critical for tablet SurfaceFlinger / HWC rotation — `ORIENTATION_0` vs `ORIENTATION_90` / `ORIENTATION_270`)
- `ls -l /dev/softdog /dev/watchdog*` (MediaTek kernel watchdog check — see Section 6)
- `dumpsys SurfaceFlinger --display-id` & `dumpsys display` (physical panel resolution, `800x1340` portrait-native vs landscape-mounted)
- `df -h /data` (confirm **≥ 25 GB free** on `/data` for unpacked 12.27 GB `system.raw` + guest `/data` + logs)
- `su -v` & `readlink /proc/self/ns/mnt` vs `readlink /proc/1/ns/mnt` (KernelSU mount-namespace check)

---

## 4. Diff: Phone (`SM-A075`) vs. Tablet (`SM-X115`) Staged Layout & Mechanics

Inspect these exact differences between a Helio G99 phone (`SM-A075` on One UI 9) and your `SM-X115` on One UI 8:

1. **Staged Directory & Files (`/data/local/tmp/oneos`)**:
   - **Scripts** (from `switcher/assets/`): `oneos_switch.sh`, `guest_prepare.sh`, `guest_start.sh`, `guest_props.sh`, `return_to_oneui.sh`, `bridges.sh`, `boot_status.sh`, `guest_google.sh`, plus helper binaries/dexes listed in `RootScript.SCRIPTS`.
   - **Image**: `system.raw` (`12,273,344,512` bytes, `OneOS_OxygenOS16_CPH2745.img`) + `system.raw.id` containing `oxygenos16-cph2745`.
   - **Overlay Set (`oxygen16` instead of A07's `hyper-hk`)**:
     - `services_patched.jar`, `oplus-services_patched.jar`, `vold_patched` (`0755`), `service.incremental_patched.so`, `surfaceflinger_patched` (`0755`), `ims-ext-common_patched.jar`, `oplus-telephony-common_patched.jar`, `OneOSGuest.apk`, `guards.txt`.
     - APEX payloads: `COMMON_PAYLOADS` + `cellbroadcast_payload.img`, `conscrypt_payload.img`, `profiling_payload.img`.
   - **No Fold/Cover Files**: Ensure `ONEOS_GUEST_FOLD=off`, `ONEOS_COVER_TSP=0`, `ONEOS_GUEST_FOLD_CONTINUE=0`, `ONEOS_GUEST_UNFOLD_PORTRAIT=0`, `ONEOS_GUEST_COMPACT_WINDOW=0`, `ONEOS_GUEST_WALLPAPER_GRID=0`.
2. **Tablet Display & Orientation (`ONEOS_GUEST_FORM=tablet`)**:
   - Unlike A07 (`ONEOS_GUEST_FORM=phone`), `SM-X115` uses `ONEOS_GUEST_FORM=tablet` so `guest_prepare.sh` injects `oplus.hardware.type.tablet`.
   - `guest_props.sh` captures `ro.surface_flinger.primary_display_orientation` into `host_install_orientation` so SurfaceFlinger/DisplayManager agree on the tablet panel's natural orientation (`800×1340` portrait-native on Tab A9).
3. **Partition Layout & MediaTek Vendor Mounts**:
   - Verify `/vendor`, `/odm`, `/product`, `/system_ext`, and `/mnt/vendor/nvcfg` / `/mnt/vendor/nvdata` / `/mnt/vendor/protect_f` (MediaTek NVRAM partitions) in `probe_out`. OneOS keeps host `/vendor` and MediaTek NVRAM mounts intact while replacing `/system` with `system.raw` inside the container mount namespace.
4. **Vold / Storage Guard (`gvld`)**:
   - `oxygen16` renames guest `vold` to `gvld` across `vold_patched`, `service.incremental_patched.so`, and `services_patched.jar`. Host `vold` continues serving One UI's underlying block/FBE layer untouched; guest `gvld` only manages `/data/local/tmp/oneos/data` emulated storage.
5. **KernelSU Mount Namespace**:
   - KernelSU can isolate root shells into a per-UID/unshared mount namespace (`umount modules` / global namespace off). Always invoke `oneos_switch.sh` via **`nsenter -t 1 -m -- sh ...`** so mounts created by `guest_prepare.sh` and `guest_start.sh` are visible to PID 1 / guest `zygote64` and torn down cleanly by `return_to_oneui.sh`.

---

## 5. Safety-First 5-Stage Incremental Validation Protocol

Run these stages strictly in order. **Do not advance to the next stage until the current stage's exit criteria pass cleanly.**

### Stage 0 — Read-Only Probe & Pre-Flight
- Run standalone Probe (Section 3.1) and `host-installd-table.sh` (Section 3.2).
- Confirm Screen Lock is set to **None / Swipe** (Hazard #1).
- Confirm **≥ 25 GB free** on `/data`.
- Confirm ADB stays connected over USB with `USB debugging` authorized (so you can pull logs and run `return_to_oneui.sh` even if the display stays black).

### Stage 1 — Stage Files & Verify Checksums (One UI Untouched)
Push scripts, `oxygen16` overlay files, and unpacked `system.raw` into `/data/local/tmp/oneos/` (or let the OneOS app stage them once the `tab-a9` profile is built):
1. Verify `system.raw` byte size (`12273344512`) and SHA-256 (`dafbb026…`).
2. Verify all 4 guard files match `guards.txt` (`cd /data/local/tmp/oneos && sha256sum -c guards.txt`).
3. Verify executable permissions (`chmod 0755`) on `*.sh`, `vold_patched`, and `surfaceflinger_patched`.
4. Confirm `host_installd.table` (from Stage 0) is placed at `/data/local/tmp/oneos/host_installd.table` if required by manual invocation.
5. **No host processes stopped yet.** If anything fails here, simply delete `/data/local/tmp/oneos` — One UI has not been touched.

### Stage 2 — Dry-Run Prepare Only (`ONEOS_PREPARE_ONLY=1`, Host Zygote Never Stopped)
Validate container rootfs staging, loop-device attachment, APEX/overlay bind mounts, `guards.txt` verification, and `guest_props.sh` **without stopping One UI's `zygote` or `system_server`**:

```bash
adb shell "su -c 'nsenter -t 1 -m -- env \
  ONEOS_APP=0 \
  ONEOS_PROFILE=tab-a9 \
  ONEOS_GUEST_FORM=tablet \
  ONEOS_GUEST_FOLD=off \
  ONEOS_COVER_TSP=0 \
  ONEOS_GUEST_FOLD_CONTINUE=0 \
  ONEOS_GUEST_UNFOLD_PORTRAIT=0 \
  ONEOS_GUEST_COMPACT_WINDOW=0 \
  ONEOS_GUEST_WALLPAPER_GRID=0 \
  ONEOS_SHARE_FILES=0 \
  ONEOS_GUEST_SEC_IMS=0 \
  ONEOS_GUEST_EDM_STUB=0 \
  ONEOS_HEAT_CAP=0 \
  ONEOS_VERBOSE_BOOT=1 \
  ONEOS_FULL_LOGS=1 \
  ONEOS_LOGCAT=1 \
  ONEOS_PREPARE_ONLY=1 \
  sh /data/local/tmp/oneos/oneos_switch.sh'"
```

**Stage 2 Exit Criteria**:
- One UI stays live the entire time.
- Inspect `/data/local/tmp/oneos/takeover.log` and `guest_prepare.log`: confirm preflight passes, `guards.txt` check passes, `system.raw` mounts cleanly on a loop device, overlay bind mounts succeed, and `ONEOS_PREPARE_ONLY=1` exits cleanly after unmounting/cleaning up.
- Run `su -c 'nsenter -t 1 -m -- sh /data/local/tmp/oneos/guest_props.sh recover'` if any snapshot was left behind, and check `mount | grep oneos` shows no leaked mounts.

### Stage 3 — First Live Boot Attempt (Tight Watchdogs + Reboot-Safe Return)
Only after Stage 2 succeeds with zero errors, run the first live switch with **every safety leash tightened**:
- **`ONEOS_RETURN_MODE=reboot`**: Use full reboot return on first bring-up (safer than `inplace` until guest stability is confirmed).
- **`ONEOS_RETURN_BLACK=120`**: Auto-return if the screen stays black for 120 seconds.
- **`ONEOS_RETURN_MAX=300`**: Hard 5-minute ceiling so a hung guest automatically returns to One UI even if ADB drops.
- **`ONEOS_RETURN_KEYS=1`**: Hold **Volume Up + Volume Down** together to trigger immediate return at any moment.
- **`ONEOS_SHARE_FILES=0`** & **`ONEOS_GUEST_SEC_IMS=0`**: Isolate One UI files and Samsung IMS completely.

```bash
adb shell "su -c 'nsenter -t 1 -m -- env \
  ONEOS_APP=0 \
  ONEOS_PROFILE=tab-a9 \
  ONEOS_GUEST_FORM=tablet \
  ONEOS_GUEST_FOLD=off \
  ONEOS_COVER_TSP=0 \
  ONEOS_GUEST_FOLD_CONTINUE=0 \
  ONEOS_GUEST_UNFOLD_PORTRAIT=0 \
  ONEOS_GUEST_COMPACT_WINDOW=0 \
  ONEOS_GUEST_WALLPAPER_GRID=0 \
  ONEOS_SHARE_FILES=0 \
  ONEOS_GUEST_SEC_IMS=0 \
  ONEOS_GUEST_EDM_STUB=0 \
  ONEOS_HEAT_CAP=0 \
  ONEOS_VERBOSE_BOOT=1 \
  ONEOS_FULL_LOGS=1 \
  ONEOS_LOGCAT=1 \
  ONEOS_RETURN_MODE=reboot \
  ONEOS_RETURN_BLACK=120 \
  ONEOS_RETURN_MAX=300 \
  ONEOS_RETURN_KEYS=1 \
  sh /data/local/tmp/oneos/oneos_switch.sh'"
```

*(Note: when running from Termux on-device instead of ADB, background the command via `nohup ... </dev/null >/data/local/tmp/oneos/manual_launch.log 2>&1 &` because stopping host `zygote` kills the Termux UI process; USB ADB shell survives zygote stop because `adbd` stays alive.)*

### Stage 4 — Manual Return & Post-Mortem Cleanup
- **To return early from ADB**: `adb shell "su -c 'nsenter -t 1 -m -- sh /data/local/tmp/oneos/return_to_oneui.sh'"`
- **Hardware fallback**: Hold **Volume Up + Volume Down** (triggers `return_to_oneui.sh`), or hold **Power + Volume Down** for ~10 s to force a clean cold reboot into stock One UI.
- **After reboot back into One UI**:
  1. Run `adb shell "su -c 'nsenter -t 1 -m -- sh /data/local/tmp/oneos/guest_props.sh recover'"`.
  2. Pull the entire log directory before clearing or retrying:
     ```bash
     adb pull /data/local/tmp/oneos/logs ./x115_boot_attempt_1
     adb pull /data/local/tmp/oneos/takeover.log ./x115_boot_attempt_1/
     ```

---

## 6. Ranked Failure Predictions & Log Triage Checklist

### Most Likely First Failure Points on `SM-X115` (Ranked)

1. **SurfaceFlinger / Mali-G57 RenderEngine & Tablet Display Orientation (Highest probability)**:
   - *Why*: `oxygenos16-cph2745` was built for a Qualcomm Adreno phone (OnePlus CPH2745). On Mali-G57 (`MT6789`), `SkiaGLRenderEngine::create` retries indefinitely if `persist.sys.renderengine.retry` is non-zero (`guest_props.sh` sets it to `0` when `/sys/class/kgsl/kgsl-3d0/gpu_model` is absent — verify that ran!). Additionally, HWC/Composer 2.x/3.x differences on MediaTek `MT6789` or portrait-native `800×1340` tablet `primary_display_orientation` can cause a black screen or `SurfaceFlinger` crash loop.
   - *Where to look*: `logcat` / `surfaceflinger.log` for `SkiaGLRenderEngine`, `HWComposer`, `gralloc`, `libmali`, `SurfaceFlinger` tombstones.
2. **MediaTek `/dev/softdog` (~100 s Kernel Panic Watchdog)**:
   - *Why*: MediaTek kernels ship `/dev/softdog` (and sometimes `/dev/watchdog`) petted by One UI's vendor watchdog daemon or `system_server`. When One UI's `system_server` is stopped during the switch, if the kernel softdog is not kept alive or disarmed, the tablet hard-reboots ~100 seconds into guest boot with a watchdog panic.
   - *Where to look*: `last_kmsg` / `/sys/fs/pstore/console-ramoops*` after reboot for `softdog`, `watchdog`, `wdt`, `aee_aed`.
3. **SELinux `plat_service_contexts` / ServiceManager Denials**:
   - *Why*: Samsung One UI 8's host SELinux policy may lack labels or `allow` rules for OnePlus `oplus.*` or `gvld` binder services if the catch-all context mapping in `guest_prepare.sh` does not match your firmware's `plat_service_contexts` layout.
   - *Where to look*: `dmesg` / `audit.log` / `logcat` for `avc: denied`, `ServiceManager: add_service`, or `gvld` registration failures.
4. **`installd` / APEX Mismatch**:
   - *Why*: If your `SM-X115` firmware build has an `IInstalld` transaction table differing from both One UI 8.0 (`9cd35614…`) and 8.5 (`a7c17883…`), or a Samsung-modified host APEX incompatible with `oxygen16`'s APEX payloads (`conscrypt`, `profiling`, `cellbroadcast`), guest `PackageManagerService` will throw `IllegalStateException` or `InstallerException` during `PHASE_WAIT_FOR_DEFAULT_DISPLAY` / package scan.
   - *Where to look*: `logcat` for `SystemServer`, `PackageManager`, `Installer`, `installd`, `Fatal signal 11` in `system_server`.
5. **MediaTek Audio / Bluetooth / Telephony HAL Hangs (Post-Zygote)**:
   - *Why*: `MT6789` uses MediaTek's `mtkfusionrild` and MediaTek audio/BT HALs (`android.hardware.audio@*`, `vendor.mediatek.hardware.*`). While non-fatal to reaching the lock/home screen, a blocking HAL call during `SystemServer` startup can delay `sys.boot_completed=1` past `ONEOS_RETURN_BLACK=120`.
   - *Where to look*: `logcat` for `Watchdog: Blocked in monitor`, `AudioFlinger`, `BluetoothManagerService`, `RILJ`.

### Exact Session Log Reading Checklist (Read in This Order)

| Order | File (under `/data/local/tmp/oneos/` or `logs/`) | What It Confirms |
|---|---|---|
| 1 | `takeover.log` | Preflight pass, `guards.txt` verification, `session.env` values, watchdog start, exact timestamp where `oneos_switch.sh` aborted or triggered return |
| 2 | `guest_prepare.log` | Loop mount of `system.raw`, `oxygen16` overlay binds, APEX payload mounts, `gvld` setup, `oplus.hardware.type.tablet` feature injection |
| 3 | `guest_start.log` | Host `zygote` stop, `surfaceflinger_patched` launch, guest `zygote64` spawn, `gvld` startup, `sys.boot_completed` polling |
| 4 | `logcat*.txt` (`logcat_guest.txt` / `logcat_all.txt`) | First `FATAL EXCEPTION`, `SystemServer` phase reached (`PHASE_SYSTEM_SERVICES_READY` → `PHASE_ACTIVITY_MANAGER_READY` → `PHASE_BOOT_COMPLETED`), `SurfaceFlinger` / `RenderEngine` errors |
| 5 | `dmesg*.txt` & `/sys/fs/pstore/console-ramoops*` | `avc: denied` SELinux blocks, Mali GPU faults, `/dev/softdog` / kernel watchdog resets |
| 6 | `data/tombstones/` | Native crashes in `surfaceflinger_patched`, `vold_patched` (`gvld`), `zygote64`, or `system_server` |

---

## 7. Next Step After First Boot Logs: Cross-SDK Fallback (`oneui95-a16`)

If `oxygen16` stalls on an OnePlus/ColorOS-specific framework or HWC issue despite Stage 2 passing cleanly, the repo's **`tab-a9`** profile is also wired into `A17_ON_A16_PROFILES` (`Profiles.withOneUi95OnA16`) so a tester build (`-Poneos.a17OnA16=true`) can offer **One UI 9.5 (`oneui95-s948b`) with the `oneui95-a16` package set** as a secondary boot target on One UI 8. Keep `oxygen16` as your first bring-up target because it shares native Android 16 (SDK 36) binder/APEX ABIs with your tablet.
