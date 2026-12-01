# Dot Launcher — Performance & Battery Benchmarking Guide

Dot Launcher is architected to avoid background services, polling loops, wake locks, network calls, and continuous animations. Because real battery impact depends on device hardware, OLED brightness, wallpaper choice, and usage patterns, use the reproducible procedures below on a physical Android 15 device to measure actual CPU, RAM, frame timing, and battery impact.

## Prerequisites
- Physical Android 15 device with USB Debugging enabled
- Release build installed (`com.dotlauncher.app`) and selected as the default Home app
- Disable charging during battery tests (`adb shell dumpsys battery unplug` or disconnect USB via Wireless ADB)

## 1. Verify Zero Background Services & Wake Locks
```bash
adb shell dumpsys activity services com.dotlauncher.app
adb shell dumpsys power | grep -i dotlauncher
```
Expected: no running background services and no held wake locks.

## 2. Measure Memory (PSS / RSS) Footprint
Open Home, scroll through the App Drawer to populate the bounded icon cache, return to Home, wait 10 seconds, then run:
```bash
adb shell dumpsys meminfo com.dotlauncher.app
```
Record `TOTAL PSS` and `Graphics` / `GL mtrack` before and after scrolling the drawer.

## 3. Measure Frame Rendering & Jank (60/90/120 Hz)
Reset frame statistics, open/close the App Drawer 10 times and fast-scroll A–Z, then capture frame percentiles:
```bash
adb shell dumpsys gfxinfo com.dotlauncher.app reset
# Perform 10x drawer open/close and scroll gestures
adb shell dumpsys gfxinfo com.dotlauncher.app framestats
```
Inspect `Janky frames`, `50th / 90th / 95th / 99th percentile` frame times.

## 4. Measure Idle CPU Usage (Home Visible & Screen Off)
Reset CPU stats and observe idle usage while sitting on Home for 5 minutes:
```bash
adb shell dumpsys cpuinfo | grep com.dotlauncher.app
```
Expected when idle on Home: ~0% CPU between minute `ACTION_TIME_TICK` updates.

## 5. Measure Battery Usage (12–24 Hour Controlled Run)
```bash
adb shell dumpsys batterystats --reset
```
Use the phone normally for 12–24 hours (compare Pure AMOLED `#000000` mode vs System Wallpaper mode at fixed display brightness), then export:
```bash
adb shell dumpsys batterystats --charged com.dotlauncher.app
```
Look at estimated power use (mAh), foreground time, CPU user/system time, and wakeup counts.
