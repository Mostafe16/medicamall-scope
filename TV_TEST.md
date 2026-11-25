# Medica Mall Scope TV Test

TV-box branch: D-pad patient UI, physical scope button capture/recording, runtime UVC quality selector, Wi-Fi view, and USB auto-launch.

Latest TV polish: patient fullscreen, D-pad steppers, UVC format labels, same-size uncompressed quality test, USB auto-start intent handling.

Capture storage fix: guaranteed app fallback for photos/videos, Gallery copy, last-photo viewer.

Dedicated home-screen mode (ported from Scope Box, ON by default): the box boots straight into Medica Mall, auto-start after boot, full screen. Technician menu: press «خروج» → PIN 2580 (switch home mode off, Android settings, exit). App id stays com.medicamall.scope.tvtest.

Technician menu fix (remote-friendly): the PIN now opens as an on-screen number pad (0–9, ⌫, ✓) you move through with the D-pad arrows + OK — no keyboard needed; the remote's number keys also work, and it opens automatically once 4 digits are entered. Fallback when «خروج» can't be reached: press BACK 3 times within 3 s in dedicated mode. "Change PIN" uses the same pad.
