#!/usr/bin/env python3
"""Verify Galaxy Tab A9 (SM-X115 / gta9) display scaling, cutout-free status bar, and bootanimation.zip STORE repacking."""
from pathlib import Path
import os
import struct
import subprocess
import tempfile
import unittest
import zipfile
import zlib

ROOT = Path(__file__).resolve().parents[1]
SWITCH_SRC = (ROOT / 'switcher/assets/oneos_switch.sh').read_text()
PREP_SRC = (ROOT / 'switcher/assets/guest_prepare.sh').read_text()
PROPS_SRC = (ROOT / 'switcher/assets/guest_props.sh').read_text()
APP_GRADLE_SRC = (ROOT / 'app-android/app/build.gradle.kts').read_text()


def make_png(w: int, h: int) -> bytes:
    """Minimal valid binary PNG containing NUL bytes to verify binary-safe ZIP STORE repacking."""
    def chunk(tag: bytes, data: bytes) -> bytes:
        return struct.pack('>I', len(data)) + tag + data + struct.pack('>I', zlib.crc32(tag + data) & 0xFFFFFFFF)
    ihdr = struct.pack('>IIBBBBB', w, h, 8, 2, 0, 0, 0)
    raw = b''.join(b'\x00' + b'\x10\x20\x30' * w for _ in range(h))
    return b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', ihdr) + chunk(b'IDAT', zlib.compress(raw)) + chunk(b'IEND', b'')


def extract_prep_helpers() -> str:
    start = PREP_SRC.index('oneos_le16() {')
    end = PREP_SRC.index('\nif [ "${ONEOS_GUEST_BOOTANIM_FIT:-1}" = 1 ]', start)
    return PREP_SRC[start:end] + '\n'


def extract_ovl_early() -> str:
    marker = "cat > \"$STAGE/tmp/ovl_early.sh\" <<'OVLEARLY'\n"
    start = SWITCH_SRC.index(marker) + len(marker)
    end = SWITCH_SRC.index('\nOVLEARLY\n', start)
    return SWITCH_SRC[start:end] + '\n'


class TabA9BootanimTest(unittest.TestCase):
    def _run_repack(
        self,
        desc: str,
        target_w: int = 800,
        target_h: int = 1340,
        trim_txt: str | None = None,
    ):
        helpers = extract_prep_helpers()
        png0 = make_png(16, 16)
        png1 = make_png(8, 12)
        with tempfile.TemporaryDirectory() as d:
            dpath = Path(d)
            work = dpath / 'work'
            (work / 'part0').mkdir(parents=True)
            (work / 'part1').mkdir(parents=True)
            (work / 'desc.txt').write_text(desc, encoding='utf-8')
            (work / 'part0/00000.png').write_bytes(png0)
            (work / 'part1/00001.png').write_bytes(png1)
            expected_names = {'desc.txt', 'part0/00000.png', 'part1/00001.png'}
            if trim_txt is not None:
                (work / 'part0/trim.txt').write_text(trim_txt, encoding='utf-8')
                expected_names.add('part0/trim.txt')
            out_zip = dpath / 'out.zip'
            # Wrapper script that mimics busybox "$BB <cmd>" using standard POSIX tools on Linux.
            bb = dpath / 'fake_bb.sh'
            bb.write_text('#!/bin/sh\nexec "$@"\n')
            bb.chmod(0o755)
            script = (
                f'BB="{bb}"\n'
                + helpers
                + f'diff=$(oneos_fit_bootanim_desc "{work}/desc.txt" {target_w} {target_h} "{work}" || true)\n'
                + 'printf "DIFF=%s\\n" "$diff"\n'
                + f'oneos_repack_store_zip "{work}" "{out_zip}"\n'
            )
            r = subprocess.run(['/bin/sh', '-c', script], capture_output=True, text=True, check=True)
            diff_line = next(l for l in r.stdout.splitlines() if l.startswith('DIFF='))[5:]
            with zipfile.ZipFile(out_zip, 'r') as zf:
                self.assertIsNone(zf.testzip())
                names = zf.namelist()
                self.assertEqual(names[0], 'desc.txt')
                self.assertEqual(set(names), expected_names)
                for info in zf.infolist():
                    self.assertEqual(info.compress_type, zipfile.ZIP_STORED, info.filename)
                self.assertEqual(zf.read('part0/00000.png'), png0)
                self.assertEqual(zf.read('part1/00001.png'), png1)
                new_desc = zf.read('desc.txt').decode('utf-8')
                new_trim = zf.read('part0/trim.txt').decode('utf-8') if trim_txt is not None else None
            return diff_line, new_desc, new_trim

    def test_aosp_phone_1080x2400_scales_to_fit_800x1340_store_mode(self):
        diff, new_desc, _ = self._run_repack('1080 2400 60\np 1 0 part0\np 0 0 part1\n')
        self.assertEqual(diff, '1080 2400 60 -> 602 1340 60')
        self.assertEqual(new_desc, '602 1340 60\np 1 0 part0\np 0 0 part1\n')

    def test_oplus_g_header_scales_and_recenters_on_800x1340(self):
        diff, new_desc, _ = self._run_repack('g 1080 1080 0 660 60\np 1 0 part0\np 0 0 part1\n')
        self.assertEqual(diff, 'g 1080 1080 0 660 60 -> g 800 800 0 270 60')
        self.assertEqual(new_desc, 'g 800 800 0 270 60\np 1 0 part0\np 0 0 part1\n')

    def test_oplus_g_header_1272x2772_scales_and_centers_on_800x1340(self):
        diff, new_desc, _ = self._run_repack('g 1272 2772 0 0 60\np 1 0 part0\n')
        self.assertEqual(diff, 'g 1272 2772 0 0 60 -> g 614 1340 93 0 60')
        self.assertEqual(new_desc, 'g 614 1340 93 0 60\np 1 0 part0\n')

    def test_trim_txt_scales_proportionally_with_desc(self):
        diff, new_desc, new_trim = self._run_repack(
            '1080 2400 60\np 1 0 part0\n',
            trim_txt='540x600+270+900\n1080x2400+0+0\n',
        )
        self.assertEqual(diff, '1080 2400 60 -> 602 1340 60')
        self.assertEqual(new_desc, '602 1340 60\np 1 0 part0\n')
        self.assertEqual(new_trim, '301x335+151+503\n602x1340+0+0\n')

    def test_already_fitting_800x1340_is_not_modified(self):
        diff, new_desc, _ = self._run_repack('800 1340 60\np 0 0 part0\n')
        self.assertEqual(diff, '')
        self.assertEqual(new_desc, '800 1340 60\np 0 0 part0\n')


class TabA9EarlyOverlayTest(unittest.TestCase):
    def test_ovl_early_replays_empty_string_cutout_fabricate(self):
        ovl_early = extract_ovl_early()
        with tempfile.TemporaryDirectory() as d:
            dpath = Path(d)
            st = dpath / 'state'
            st.mkdir()
            # Saved by ovl_save when gxo is called with empty string "": trailing space before EOF.
            (st / 'OneOSCutout').write_text(
                'fabricate --target android --name OneOSCutout android:string/config_mainBuiltInDisplayCutout string ',
                encoding='utf-8',
            )
            log_file = dpath / 'calls.log'
            fake_bb = dpath / 'fake_bb.sh'
            fake_bb.write_text(
                '#!/bin/sh\n'
                '# Args: nsenter -t <pid> -m /system/bin/sh /data/oneos_genv.sh <cmd...>\n'
                'shift 6\n'
                'cmd="$1"; shift\n'
                'case "$cmd" in\n'
                '  */service) echo "Service statusbar: found" ;;\n'
                '  */pidof) exit 1 ;;\n'
                '  */cmd)\n'
                '    if [ "$1" = overlay ] && [ "$2" = list ]; then\n'
                '      echo "[x] com.android.shell:OneOSCutout"\n'
                '    else\n'
                f'      printf "CALL(%d):" "$#" >> "{log_file}"\n'
                f'      for a in "$@"; do printf " <%s>" "$a" >> "{log_file}"; done\n'
                f'      printf "\\n" >> "{log_file}"\n'
                '    fi ;;\n'
                'esac\n'
                'exit 0\n',
                encoding='utf-8',
            )
            fake_bb.chmod(0o755)
            script_path = dpath / 'ovl_early.sh'
            script_path.write_text(ovl_early, encoding='utf-8')
            script_path.chmod(0o755)
            r = subprocess.run(
                ['/bin/sh', str(script_path), str(os.getpid()), str(fake_bb), str(st)],
                capture_output=True,
                text=True,
                check=True,
            )
            self.assertIn('on before SystemUI: OneOSCutout', r.stdout)
            calls = log_file.read_text(encoding='utf-8')
            self.assertIn(
                'CALL(9): <overlay> <fabricate> <--target> <android> <--name> <OneOSCutout> <android:string/config_mainBuiltInDisplayCutout> <string> <>',
                calls,
            )
            self.assertIn('CALL(5): <overlay> <enable> <--user> <0> <com.android.shell:OneOSCutout>', calls)


class TabA9ConfigWiringTest(unittest.TestCase):
    def test_switch_preflight_and_activator_enforce_tab_a9_display_and_cutout(self):
        self.assertIn('tab-a9:*|*:SM-X115*:*|*:*:gta9) HOST_TAB_A9=1 ;;', SWITCH_SRC)
        self.assertIn('elif [ $GUEST_TAB_A9 = 1 ]; then', SWITCH_SRC)
        self.assertIn('wm size reset -d 0', SWITCH_SRC)
        self.assertIn('wm size 800x1340 -d 0', SWITCH_SRC)
        self.assertIn('display_density_index_manual', SWITCH_SRC)
        self.assertIn('OneOSCutout android:string/config_mainBuiltInDisplayCutout string \\"\\"', SWITCH_SRC)
        self.assertIn('gdim OneOSStatusBarHeight android android:dimen/status_bar_height=\\$TSBH', SWITCH_SRC)
        self.assertIn(r'com\\.android\\.internal\\.display\\.cutout\\.emulation\\.', SWITCH_SRC)
        # Stable display size overlays must be fabricated BEFORE the SystemUI restart so they apply immediately.
        stable_idx = SWITCH_SRC.index('OneOSStableWidth')
        suir_idx = SWITCH_SRC.index('if [ -n \\"\\$SUIR\\" ]; then')
        self.assertLess(stable_idx, suir_idx)
        self.assertIn('Tab A9: com.android.launcher restarted for display layout update', SWITCH_SRC)

    def test_guest_props_sets_240_dpi_strips_phone_zoom_and_zeroes_screenhole_for_tab_a9(self):
        self.assertIn('tab-a9:*|*:SM-X115*:*|*:*:gta9) HOST_TAB_A9=1 ;;', PROPS_SRC)
        self.assertIn('for LD in ro.sf.lcd_density ro.sf.init.lcd_density; do', PROPS_SRC)
        self.assertIn(r'ro\.density\.screenzoom', PROPS_SRC)
        self.assertIn(r'ro\.oplus\.display\.wm_size_resolution_switch_support=', PROPS_SRC)
        self.assertIn('SM-A*|SM-M*|SM-X51*|SM-X115*)', PROPS_SRC)
        self.assertIn('ro.oplus.display.screenhole.position', PROPS_SRC)
        self.assertIn('h="0,0:0,0"; what="cutout-free tablet panel"', PROPS_SRC)

    def test_guest_prepare_omits_oplus_tablet_feature_on_phone_oxygenos16_for_tab_a9(self):
        self.assertIn('grep -q \'^  "image": "oxygenos16-\' "$STAGE/.oneos_stage"', PREP_SRC)
        self.assertIn('oplus.hardware.type.tablet left out to avoid off-screen pad grid/chin', PREP_SRC)
        self.assertIn('my_*/media/bootanimation/*bootanimation*.zip', PREP_SRC)

    def test_app_version_code_bumped_to_trigger_stage_script_refresh(self):
        import re
        m = re.search(r'versionCode\s*=\s*(\d+)', APP_GRADLE_SRC)
        self.assertIsNotNone(m)
        self.assertGreaterEqual(int(m.group(1)), 206)

    def test_tab_a9_bluetooth_audio_software_a2dp_and_watch_wiring(self):
        start_src = (ROOT / 'switcher/assets/guest_start.sh').read_text()
        self.assertIn('guest_props: Tab A9 dropped guest Bluetooth offload props:', PROPS_SRC)
        self.assertIn('Tab A9: software LE Audio', PROPS_SRC)
        self.assertIn('if [ "${ONEOS_GUEST_BT_OFFLOAD:-0}" = 0 ] && [ "$HOST_TAB_A9" = 1 ]; then', PROPS_SRC)
        self.assertIn('QTI:*|*[Mm]edia[Tt]ek*:*|*:*mt[0-9]*:*', PREP_SRC)
        self.assertIn('if [ -n "$BT_SKUFRAG" ] && grep -qs \'ISehBluetoothAudioProviderFactory\' "$BT_SKUFRAG"; then', SWITCH_SRC)
        self.assertIn('BT_PLAT=$(getprop ro.board.platform)', SWITCH_SRC)
        self.assertIn('tab-a9:*|*:SM-X115*:*|*:*:gta9) HOST_TAB_A9_GS=1 ;;', start_src)
        self.assertIn('Samsung:*|*:SM-X115*:*|*:*:gta9) ;;', start_src)
        self.assertIn('setprop log.tag.AHAL_BluetoothAudioPort I 2>/dev/null', start_src)

    def test_tab_a9_guest_props_disables_a2dp_and_le_offload(self):
        block_start = '    drop_new() {\n'
        block_end = '    # Exynos (0.5.10):'
        code = block_start + PROPS_SRC.split(block_start, 1)[1].split(block_end, 1)[0]
        with tempfile.TemporaryDirectory() as tmp:
            t = Path(tmp)
            stage = t / 'stage'
            rootfs = t / 'rootfs'
            (rootfs / 'system/framework').mkdir(parents=True)
            (rootfs / 'system/framework/oplus-services.jar').write_text('')
            stage.mkdir()
            new = t / 'new'
            host = t / 'host'
            ovr = t / 'ovr'
            rp_log = t / 'rp.log'
            new.write_text(
                'ro.bluetooth.a2dp_offload.supported=true\n'
                'persist.bluetooth.a2dp_offload.disabled=false\n'
                'ro.bluetooth.leaudio_offload.supported=true\n'
                'persist.bluetooth.leaudio_offload.disabled=false\n'
                'bluetooth.sco.managed_by_audio=true\n'
            )
            host.write_text('ro.product.model\nro.product.device\n')
            rp = t / 'rp'
            rp.write_text(f'#!/bin/sh\necho "$*" >> "{rp_log}"\n')
            rp.chmod(0o755)
            prelude = (
                'getprop() {\n'
                '  case "$1" in\n'
                '    ro.product.model) echo SM-X115 ;;\n'
                '    ro.product.device) echo gta9 ;;\n'
                '    *) echo "" ;;\n'
                '  esac\n'
                '}\n'
            )
            env = dict(os.environ)
            env.update({
                'STAGE': str(stage),
                'ROOTFS': str(rootfs),
                'NEW': str(new),
                'HOST': str(host),
                'OVR': str(ovr),
                'RP': str(rp),
                'ONEOS_PROFILE': 'tab-a9',
                'ONEOS_GUEST_FORM': 'tablet',
            })
            res = subprocess.run(['sh', '-c', prelude + code], env=env, capture_output=True, text=True, check=True)
            self.assertEqual('', res.stderr)
            out_new = new.read_text()
            self.assertNotIn('ro.bluetooth.a2dp_offload.supported=', out_new)
            self.assertNotIn('ro.bluetooth.leaudio_offload.supported=', out_new)
            self.assertNotIn('bluetooth.sco.managed_by_audio=', out_new)
            self.assertIn('persist.bluetooth.a2dp_offload.disabled=true\n', out_new)
            self.assertIn('persist.bluetooth.leaudio_offload.disabled=true\n', out_new)
            self.assertTrue((stage / 'guest_bt_sw').exists())


if __name__ == '__main__':
    unittest.main()
