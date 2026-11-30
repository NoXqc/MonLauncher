# Performance measurements

`Measure.ps1` drives MonLauncher over adb through a fixed scenario and records memory, frame timing and start-up
times, so builds can be compared. Results go to `local/perf/` (gitignored) as JSON plus a Markdown summary.

```powershell
./tools/perf/Measure.ps1 -Serial <device-ip>:5555 -Label after-wallpaper-fixes -Runs 3
```

- Measure **release** builds. Debuggable builds are several times slower and the script warns about them.
- One run takes about 4 minutes and uses the device the whole time.
- MonLauncher must be the Home app. The wallpaper phase needs at least two wallpapers in the library and the icon
  pack phase needs an icon pack installed; without them those phases are skipped and marked as skipped.
- The scenario puts the wallpaper and icon pack back to what they were. It opens Android settings
  (for cold-start and background phases) but no other app.
- Every OK press first checks which item is focused, and the run stops if it isn't the expected one.
  Arrow keys are never followed by OK without that check.
- Works on Android 11 and later, at 720p and 1080p.

Quicker checks:

- `-FramesOnly 4` runs just the dock + grid sequence. The first run after an install or restart is a warm-up.
- `-CompileFirst` compiles the app before measuring. A fresh install isn't compiled yet and runs slower until
  Android does it in the background, so use it whenever builds installed at different times are compared. It asks
  for `speed`, but Android 14 (the onn 4K Plus) compiles to `speed-profile`, like its own background job; each
  result records the state that was measured.
- `-WallpaperLeakCheck 3` reads memory after every 6 wallpaper switches, to see whether memory keeps climbing.

Reading the memory numbers:

- **Total PSS** is the launcher's own memory. **Device DMA-BUF** is the whole device's GPU buffer memory, where
  GPU-only (hardware) bitmaps live; PSS leaves it out. When comparing builds that differ in hardware bitmaps,
  compare PSS + DMA-BUF at the same point of the scenario.
- Frame numbers only mean something on real hardware. On an emulator, use memory and "process gone" results only.

`Report.ps1` rebuilds the Markdown summary, and can combine result files from separate sessions:

```powershell
./tools/perf/Report.ps1 -Json a.json, b.json -Label baseline -OutPath local/perf/baseline.md
```

## Recording the baseline profile

`app/src/main/baseline-prof.txt` lists the classes and methods used at start-up and in common use, so Android
compiles them ahead of time instead of running them interpreted for the first days after an install. To record it
again after big changes:

1. Build with readable names: `./gradlew :app:assembleRelease -PprofileBuild` (never distribute this build).
2. Install it on a device and run `Measure.ps1 -Runs 1` once, to exercise start-up, the dock, the grid and the panels.
3. Export and pull the profile:
   ```powershell
   adb shell pm dump-profiles --dump-classes-and-methods mon.launcher
   adb pull /data/misc/profman/mon.launcher-primary.prof.txt
   adb shell rm /data/misc/profman/mon.launcher-primary.prof.txt
   ```
4. Copy the file over `app/src/main/baseline-prof.txt`, then build and install a normal release build.
