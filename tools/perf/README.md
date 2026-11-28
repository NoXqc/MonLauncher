# Performance measurements

`Measure.ps1` drives MonLauncher over adb through a fixed scenario and records memory, frame timing and start-up
times, so builds can be compared. Results go to `local/perf/` (gitignored) as JSON plus a Markdown summary.

```powershell
./tools/perf/Measure.ps1 -Serial <device-ip>:5555 -Label after-wallpaper-fixes -Runs 3
```

- Measure **release** builds. Debuggable builds are several times slower and the script warns about them.
- One run takes about 7 minutes and uses the device the whole time.
- MonLauncher must be the Home app, with at least two wallpapers in its library and at least one icon pack
  installed (so there are two icon pack choices).
- The scenario puts the wallpaper and icon pack back to what they were. It opens Android settings
  (for cold-start and background phases) but no other app.
- Every OK press first checks which item is focused, and the run stops if it isn't the expected one.
  Arrow keys during the frame-timing phase are never followed by OK.

Frame numbers only mean something on real hardware; on an emulator, use memory and "process gone" results only.

`Report.ps1` rebuilds the Markdown summary, and can combine result files from separate sessions:

```powershell
./tools/perf/Report.ps1 -Json a.json, b.json -Label baseline -OutPath local/perf/baseline.md
```
