# ThermalCore Web — Slot-30
**v0.1.0 CANDIDATE — hardware and browser behavior not user-verified.** This is a standalone, mobile-first browser application for FLIR ONE Gen 3 (Android USB-C, target P/N 435-0005-01). No APK, backend, external libraries or uploads are required. All imaging is local in browser memory.

## Open on Android
1. In [GitHub Pages settings](https://github.com/auxz2jz/Slot-30/settings/pages), choose Deploy from a branch, main, / (root), Save. Pages deployment has not been enabled or verified by this agent.
2. Once GitHub reports deployment successful, open https://auxz2jz.github.io/Slot-30/ in **Google Chrome** (not an embedded browser).
3. Tap Demo to try the viewer, then Disconnect. Close the official FLIR app, plug in the camera, turn it on, and tap Connect FLIR. Grant USB permission when prompted.
4. A real live frame must produce status "live" and source "USB"; demo is explicitly simulated. If connecting or reading fails, tap Copy full diagnostics or Export diagnostics and share the report after reviewing it. If the USB request hangs, disconnect/unplug.
5. Use Test This Version to exercise the decoder, demo, USB and exports; progress persists locally.

## Implemented candidate features
- WebUSB permission, USB descriptor logging, experimental FLIR startup and bulk frame decoding for Gen 3 80×60 layout.
- Six palettes, 1–16× digital zoom, pinch, pan, tap-to-sample, fullscreen, freeze, 80×60 through 1280×960 display interpolation, contrast, edge sharpening and temporal smoothing.
- Visible JPEG decode and approximate visible/thermal blending (not registered MSX).
- PNG snapshots, raw-count JSON, and browser MediaRecorder video (up to roughly 50 MB, browser dependent).
- Bounded persistent diagnostic trace (600 entries), global export/copy, stream stall indication, guided tests.

## Hardware limitations and protocol references
FLIR's nonstandard interface alternate-setting sequence may be rejected by Chromium/WebUSB or Android USB handling even if permission succeeds. The candidate attempts the documented configuration 3, interfaces 1 and 2, standard SET_INTERFACE control requests and bulk endpoint 5. It does not modify firmware, bypass browser security, or require a native APK. If the browser rejects the protocol, a native Android USB bridge or Raspberry Pi bridge is the next option. The app is not a calibrated thermometer: it exposes uncalibrated raw counts only; temperature conversion requires validated calibration. Digital enlargement and sharpening cannot create independent thermal samples. AI enhancement, multi-frame spatial reconstruction, calibrated temperature tools, true optical registration and PWA offline installation are not implemented in this version. Demo is not proof of hardware access. The official FLIR app may need to be closed before opening the USB device.
Protocol facts: https://github.com/opportunity-hack/thermaspace.org (README protocol description and flirone.py frame layout); https://github.com/infincia/flir-one-documentation ; https://developer.mozilla.org/en-US/docs/Web/API/WebUSB_API .
This is an independently written JavaScript implementation based on documented wire-format facts.

## Verification and next task
Source commit b2d38226b5af272642112605a9ee69c9e67503eb. JavaScript syntax passed; mocked browser startup, synthetic split-packet parser (4,800 samples), demo frame and zoom-button state passed. The first mocked run lacked the performance API; supplying a mock resolved the test-harness issue. Real browser rendering, touch, USB, optical JPEG, media recording and actual temperature calibration are unverified. No user-verified baseline yet.
Task TC-001: initial candidate, implemented and mock-tested. TC-002: enable Pages, run guided test on actual Android/FLIR, export full diagnostics and identify first failing USB stage; completion requires live decoded frames. TC-003: add calibrated temperature conversion only after capturing and validating sensor-specific data. TC-004: improve registration, spatial reconstruction and offline install. If TC-002 fails because of unsupported WebUSB behavior, investigate native bridge without attempting repetitive protocol guesses. Next task model recommendation: medium reasoning for evidence-led diagnostics; escalate to high if alternate-interface handling needs investigation.

## Diagnostics coverage and recovery
Connect: request, descriptor layout (VID/PID and interfaces only), config, claims, control-transfer results, frame count, byte count and first frame, errors and stall. Demo: source and rendered frames. Image controls: settings snapshots, gesture results, processing time. Exports: requested actions and size where available; video output is browser-dependent. Guided test: decoder automatic check, demo/USB evidence plus human review, export manual inspection; failure is explicitly recorded. Global reports include current settings, stage, state, metrics and retained trace. No image, raw thermal array, USB serial number or GPS is logged. Images and raw files are explicitly exported by the user only. Storage is local and bounded; browser crash/power loss may lose recent data. Some actions have incomplete failure or result instrumentation; improve coverage after real hardware evidence. Review diagnostics before sharing. This is a public repo: do not commit captured imagery, raw frames or private diagnostics.
See AGENTS.md for global project rules.
