# ObdScan

A native Android (Kotlin + Jetpack Compose) OBD-II scan tool built for the
Vlinker MC+ Bluetooth adapter, designed to be **read-only** everywhere
except a single, explicitly confirmed "clear codes" action, and to work
across car brands rather than being built around one.

## Features

- Stored, pending and permanent fault codes, with plain-English descriptions,
  common causes, DIY difficulty and typical cost, from the open [OBDex](https://github.com/foerbsnavi/OBDex)
  database (bundled, auto-updatable, CC0)
- Freeze frame, with history and comparison across scans
- Live data with tap-to-explain readings, multi-select graphing, and
  auto-reconnect
- Guided, read-only diagnostic walkthroughs for common code families
  (sensors, fuel trim, O2 circuit, EVAP, misfire, catalyst) that compare a
  live snapshot against what physics says it should read
- Cross-code pattern insights (e.g. lean codes on both banks usually share
  one root cause)
- Mode 06 self-test results, correctly scaled per the SAE J1979
  Unit-and-Scaling-ID table, with best-effort test labels only where
  multiple sources corroborate them
- Mode 09 ECU info (calibration ID, CVN, ECU name) and emissions readiness
  monitors, each with a tap-to-explain description
- Vehicle-specific manufacturer signals via the open [OBDb](https://github.com/OBDb)
  database, entirely read-only
- A code watchlist and a battery/vehicle sanity check
- Demo Mode: try every screen with a simulated car, no adapter needed

**Deliberately excluded:** actuator or bi-directional control, ECU coding,
security access or any kind of write beyond clearing codes, dashboards,
alerts, a trip computer, PDF/export, and multi-vehicle garage support.

## Building

1. Install [Android Studio](https://developer.android.com/studio) (it will
   offer to generate the Gradle wrapper on first open if it's missing).
2. Open this folder as a project.
3. Run on a device with Android 13 (API 33) or newer, or use Demo Mode in
   the emulator.

### Building without a desktop

Every push to `main` builds a debug APK automatically on GitHub's own
servers - see **Actions -> (latest run) -> Artifacts**. Pushing a version
tag (`git tag v0.1.0 && git push origin v0.1.0`) additionally publishes it
to the **Releases** page as a normal downloadable APK. See
[`.github/workflows`](.github/workflows) for how this works.

## Data sources and attribution

- Fault code definitions: [OBDex](https://github.com/foerbsnavi/OBDex) (CC0-1.0)
- Manufacturer-specific signals: [OBDb](https://github.com/OBDb) (CC BY-SA 4.0)
- Mode 06 Unit-and-Scaling-ID table: derived from the SAE J1979 table as
  documented in the open-source [scapy](https://github.com/secdev/scapy) project

## License

MIT - see [LICENSE](LICENSE). The bundled data above keeps its own license,
noted in-app wherever it's shown.
