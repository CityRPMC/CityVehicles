# CityVehicles (v1.18)

High-performance native `ItemDisplay` & optional ModelEngine vehicle plugin for **Paper 26.3+ (Java 25)**.

## Production Fleet (39 Blockbench Studio Vehicles)

All 39 fleet vehicles ship with seamless pixel-art atlases, curved wheel arches, solid alloy rims, sculpted interiors, elevated F1 windshield sightlines, custom 16×16 key icons, live RGB body tinting, and **11 GPU-animated VIP FX wraps** (`magma`, `inferno`, `frost`, `gold`, `sunset`, `checkmate`, `aurora`, `sakura`, `neon`, `toxic`, **`kitty`** — `429` animated wrap models total).

| Category | Vehicles |
| :--- | :--- |
| **Emergency & City Service** | `cv_police`, `cv_police_heli`, `cv_ambulance`, `cv_fire_truck`, `cv_taxi`, `cv_city_bus`, `cv_garbage_truck`, `cv_dump_truck`, `cv_tow_truck` |
| **Supercars & Performance** | `cv_lamborghini`, `cv_hypercar`, `cv_supercar`, `cv_porsche`, `cv_sport_coupe`, `cv_kitty_coupe` (Hello Kitty Skyline), `cv_muscle` |
| **Everyday & Luxury** | `cv_sedan`, `cv_luxury_sedan`, `cv_hatchback`, `cv_classic_cruiser`, `cv_luxury_suv`, `cv_gwagon`, `cv_limousine` |
| **Trucks, Utility & Off-Road** | `cv_cybertruck`, `cv_pickup`, `cv_offroad_jeep`, `cv_delivery_van`, `cv_box_truck`, `cv_forklift`, `cv_atv` |
| **Bikes & Micromobility** | `cv_sportbike`, `cv_scooter`, `cv_bicycle` |
| **Aircraft** | `cv_helicopter`, `cv_prop_plane`, `cv_private_jet` |
| **Marine** | `cv_speedboat`, `cv_jetski`, `cv_yacht` |

## Key Features
- **Strict Ownership & Sharing** — owner-only driving by default, per-vehicle shared drivers (`/v share`, GUI picker), corporate fleet garages (`corp:<name>`), key generation invalidation (`/v rekey`), and optional **CityMarriage (`MarriagePaper`)** spouse auto-sharing (`ownership.share-with-spouse: false`).
- **4-Component Repair & Minetorio Crafting API (v1.17–v1.18)** — timed channeling repairs for `Engine`, `Body`, `Tires`, and `Battery`, hood-open engine requirement, mechanic speed/bonus multipliers, Minetorio Spare Parts support, and `VehicleCraftingApi` (`Bukkit.getServicesManager()`). Full Service overhauls and Insurance Claims restore all 4 subsystems.
- **P2P Anti-Scam Contracts** — rentals, leases, and financing (`/v contract`) with vehicle fingerprinting, escrowed deposits, damage deductions, title locking, auto-rekeying, and clickable chat `[✔ Accept]` / `[✖ Decline]` buttons.
- **Cruise Control / Speed Limiter** — `/v cruise [kmh|off]` locks target speed or caps throttle below CityRP speed cameras with a live `[CRUISE <kmh>]` HUD badge; cancels automatically on brake, Spacebar, or driver dismount.
- **Upgraded GUIs** — Garage **fixed 2-row bottom bar** (Tickets, Contracts, Dealership, Fuel Shop, Handbook, Driver Prefs + Prev, Filter, Switch Garage, Store All Active, Sort, Next), 4-part health & **Odometer** lore, Shift+Left **Locate**; Dealership **sort** & **search** (`/v shop <query>`); Dashboard **hood, doors, signals, engine, unit-aware cruise, dump bed, diagnostics + odometer, Radio Station Picker, Access & Keys (Spouse status + Re-Key), Driver Prefs & FX Wrap Picker** (all 11 wraps incl. `kitty`).
- **Tickets, Contracts, Access, Radio & Driver Prefs GUIs** — `/v tickets` (pay / Pay All / police waive), `/v contract` (accept / decline / pay / return / cancel), `/v shared gui` (shared drivers, lock toggle, live `MarriagePaper` spouse status, Re-Key), `/v radio` (pick station or personal mute respecting `radio.hearing-radius`), and `/v prefs` (**km/h ↔ mph**, `FULL/COMPACT/MINIMAL` HUD, personal radio mute — persisted in SQLite).
- **Odometer & Lifecycle Safety** — persisted `odometer_km` per vehicle, optional disconnect grace-period auto-store (`limits.store-on-quit-minutes`), world-unload protection preserving persistent parking, and quit-time memory cleanup.
- **Fuel Grade Safety, Luxury Tax & Economy Routing** — physical gas pumps enforce `GASOLINE` / `DIESEL` / `AVIATION_JET` compatibility (vehicles and partially-filled Jerrycans) and route revenue to optional `CityCorp` owners (`corp:<name>`) or `CityTaxes` (`route-fuel-to-treasury`, `route-rentals-to-treasury`, opt-in periodic `vehicle-tax-enabled`). Jerrycans support `Shift + Right-Click` full pours.
- **Ops, Diagnostics & CI** — `/cvadmin doctor` (hook checks, orphaned templates, config warnings, DB size), online safe SQLite snapshot via `/cvadmin backup` (`VACUUM INTO`), and GitHub Actions CI (`.github/workflows/ci.yml`) uploading the built JAR artifact on every push/PR.
- **Smart Alerts, Find & Safe Item Delivery** — concise one-line join alerts (only when tickets, impounds, expiring reg/insurance, or urgent contracts exist), multi-vehicle `/v find` with distance & compass direction, clickable ticket/offer buttons, `/v decline`, and overflow-safe item drops (`giveItemOrDrop`).
- **Configurable Messages** — bundled `messages.yml` (23 keys, `prefix`, `enable-minimessage` with legacy `&` fallback) wired across core command, fuel, mechanic, tax, backup, and listener flows.
- **Articulated Native Rendering** — `ItemDisplay` rigs, stationary sleep culling, 48-block detail culling, optional ModelEngine blueprints, Floodgate Bedrock fallback, flatbed winch loading (`/v load`/`/v unload`), articulated dump beds (`/v dump`), headlight beams, 3D garage bays (`/v bay`), guided transit routes, and 10Hz MSPT-throttled ambient NPC traffic.
- **Soft-Hooks** — Vault, PlaceholderAPI, ModelEngine, Nexo, WorldGuard, Floodgate, CityPolice, CityCorp, CityTaxes, CityHealth, and MarriagePaper.

## Commands
- `/cv` (`/cityvehicles`, `/v`, `/vehicle`, `/vehicles`) — `<guide|garage|bay|shop [query]|fuel|paint|fx [wrap|none]|cruise [speed|off]|prefs [unit|hud|radio]|radio [station|off|mute]|horn|lock|lights|siren|doors|signal|dump|camera|hood|diagnose|rename|recover|hitch|unhitch|load|unload|share|unshare|shared [gui]|plate|contract [gui|list|...]|tickets [gui|list|pay]|insurance|register|engine|rekey|find [plate]|sell|accept|decline|mechanic|clamp|impound|release|loadprisoner>`
- `/cvgarage` (`/cvg`, `/garage`, `/garages`) — `[open|create|delete|share|unshare|members|rename|transfer|addcar]`
- `/cvfuel` (`/cvgas`, `/fuel`, `/gas`) — `[shop|fill]`
- `/cvadmin` (`/cva`, `/vadmin`, `/vehicleadmin`, `/vehiclesadmin`) — `<spawn|showroom|removeshowroom|givekey|givefx|giveitem|givevoucher|bay|pump|route|road|impoundzone|camera|audit|ticket|migrate|reload|calibrate|generatepack|impound|release|perf|stats|doctor|backup>`

### PlaceholderAPI (`%cityvehicles_*%`)
- **Player / Offline:** `owned_count`, `active_count`, `impounded_count`, `garage_limit`, `tickets_count`, `tickets_owed`, `agreements_count`, `speed_unit`, `riding`
- **Active Vehicle:** `speed`, `speed_preferred`, `odometer`, `odometer_mi`, `gear`, `cruise_speed`, `fuel`, `fuel_max`, `fuel_pct`, `health`, `health_max`, `health_pct`, `engine_health`, `body_health`, `tire_health`, `battery_health`, `name`, `plate`, `template`, `template_id`, `vipfx`, `locked`

## Building from Source
Requires **Java 25** (Gradle toolchain) and **Python 3.10+** (pure stdlib, no pip dependencies) to rebuild the resource pack.
```bash
# Optional: rebuild src/main/resources/pack/CityVehicles-Pack.zip from assets_bbmodel/
./gradlew buildResourcePack   # or: python3 scripts/build_default_pack.py

./gradlew clean test shadowJar
```
