# Repository Instructions (ClusterPad)

1. **Always keep [`HANDOVER.md`](./HANDOVER.md) up to date**: whenever you make an important change (feature, bug root cause/fix, version bump, firmware offset/protocol/U-disk package change, safety gate change, repo URL/visibility change, or new field-test finding), update `HANDOVER.md` in the same change/commit.
2. **Android build constraints**: `android-app/` uses **no Gradle and no external dependencies**, compiles with `-source 1.8 -target 1.8` against `android.jar` (`minSdk 28` / `targetSdk 28`).
3. **Safety red lines**: Never weaken `SafetyGuard` hard blocks (moving speed `|speed| > 0.5 m/s`, corrupt/zip-bomb archive, invalid UPDF container, triple CRC failure). Keep disclaimer modals present on first launch and before every flash/rollback.
4. **Do not modify verified firmware binaries/offsets** (`firmware/cp_firmware.c`, `firmware/cp_v5_firmware.c`, `firmware/*.bin`, `firmware/*.zip`) without disassembly evidence, full rebuild (`python3 firmware/build_dynamic.py --mode=all && python3 firmware/build_v5.py`), and `python3 analysis/verify_stub.py`.
5. **Verification**: Run `bash android-app/tests/run_tests.sh` and `bash build_apk.sh` (in `android-app/`) for Android changes; run C ASan/UBSan/TSan tests for firmware changes.
