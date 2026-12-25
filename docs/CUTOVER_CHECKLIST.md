# VehiclesPlus → CityVehicles Cutover & Rollback Checklist

Use this checklist when moving a production database from `VehiclesPlus` to `CityVehicles`.

## 1. Pre-Cutover Backup & Dry-Run (Staging)
- [ ] Take a full backup of `plugins/VehiclesPlus/data.db` (plus `-wal` / `-shm` if present) and store it off-server.
- [ ] Copy `VehiclesPlus/` to a **staging** server running Paper `26.3+` (Java 25) and `CityVehicles`.
- [ ] Run **`/cvadmin migrate --dry-run <vpDir> <vpDb>`** (read-only; writes zero bytes to `CityVehicles/data.db`).
- [ ] Review the dry-run report:
  - Total vehicles & active garages (empty placeholder garages are skipped automatically).
  - Unmapped legacy models (must be empty or confirmed intentional).
  - Trunk item slot totals.
  - Duplicate license plates (resolve if needed).

## 2. Production Cutover
- [ ] Announce maintenance and stop the server cleanly.
- [ ] Archive `plugins/VehiclesPlus-*.jar` (move out of `plugins/` into a backup folder — do **not** delete `VehiclesPlus/data.db` yet).
- [ ] Install `CityVehicles-1.18.jar` into `plugins/` and load the bundled `CityVehicles-Pack.zip` (~1.2 MB) into your pack pipeline (Nexo / ItemsAdder / `server.properties`).
- [ ] Start the server and verify console logs show zero errors.
- [ ] Run **`/cvadmin migrate`** (or restore your pre-migrated `CityVehicles/data.db`).
- [ ] Run **`/cvadmin doctor`** and confirm:
  - SQLite `schema v2` reported cleanly.
  - Installed hooks show `✔` (zero `FAILED` hooks).
  - Orphaned templates count is `0`.
- [ ] Run **`/cvadmin backup`** right after cutover to capture a clean baseline snapshot.

## 3. Smoke Checks
- [ ] Player opens `/garage` → vehicles, plates, paint, and trunks appear intact.
- [ ] Spawn, drive, lock/unlock, store, and re-open trunk → zero item loss or errors.
- [ ] Verify `/v help`, `/v prefs` (`OFF`/bar/hints/lowfuel), `/v plates`, and LuckPerms groups (`docs/PERMISSIONS.md`).

## 4. Rollback Plan
If a critical issue appears during cutover:
1. Stop the server.
2. Move `CityVehicles-1.18.jar` out of `plugins/`.
3. Restore `VehiclesPlus-*.jar` and the untouched pre-cutover `plugins/VehiclesPlus/data.db`.
4. Start the server and verify players' VehiclesPlus garages load normally.
