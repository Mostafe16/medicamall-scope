# Medica Mall Scope TV Test

TV-box branch: D-pad patient UI, physical scope button capture/recording, runtime UVC quality selector, Wi-Fi view, and USB auto-launch.

Latest TV polish: patient fullscreen, D-pad steppers, UVC format labels, same-size uncompressed quality test, USB auto-start intent handling.

Capture storage fix: guaranteed app fallback for photos/videos, Gallery copy, last-photo viewer.

Dedicated home-screen mode (ported from Scope Box, ON by default): the box boots straight into Medica Mall, auto-start after boot, full screen. Technician menu: press «خروج» → PIN 2580 (switch home mode off, Android settings, exit). App id stays com.medicamall.scope.tvtest.

Technician menu fix (remote-friendly): the PIN now opens as an on-screen number pad (0–9, ⌫, ✓) you move through with the D-pad arrows + OK — no keyboard needed; the remote's number keys also work, and it opens automatically once 4 digits are entered. Fallback when «خروج» can't be reached: press BACK 3 times within 3 s in dedicated mode. "Change PIN" uses the same pad.

Medica Mall home screen (Nov 29): in dedicated mode the box now boots into a Medica Mall home screen (HomeActivity) instead of the exam screen: full-screen logo for 2.5 s, then a white screen with one icon only («Medica Mall Scope», OK opens it). «خروج» in the exam screen goes back to that home screen. Technician menu (PIN 2580): from the home screen press MENU, long-press OK on the icon, BACK ×3, or just type the PIN on the remote's number keys; from the exam screen «خروج» → «إعدادات الفني». Menu items now act directly (open the box's original launcher, Android settings, switch Medica Mall mode off/on) instead of relying on the home-settings screen, which many TV boxes lack.

## Home-screen guard (boxes that keep their own launcher)
Some box firmwares never let another app become the default home. On those boxes the technician menu shows
«⭐ ثبّت شاشة Medica Mall». It opens Accessibility settings; switching on «Medica Mall • الشاشة الرئيسية» makes
the box jump back to the Medica Mall logo + icon screen whenever its original launcher comes up.
«فتح شاشة الجهاز الأصلية (مؤقتاً)» pauses this for 10 minutes; turning Medica Mall mode off stops it.
The app also offers this by itself on the next start if the home chooser was already shown once and did not stick.
