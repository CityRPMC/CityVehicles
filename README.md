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
- **Upgraded GUIs** — Garage **filter** (`ALL/ACTIVE/IMPOUNDED/SHARED`), **sort** (`NAME/SPEED/PLATE/HEALTH`), **Store All Active**, Shift+Left **Locate**, 4-part health & insurance/reg lore; Dealership **sort** & **search** (`/v shop <query>`); Dashboard **hood, doors, signals, engine, cruise, dump bed, diagnostics & FX Wrap Picker** (all 11 wraps incl. `kitty`).
- **Fuel Grade Safety & Economy Routing** — physical gas pumps enforce `GASOLINE` / `DIESEL` / `AVIATION_JET` compatibility (vehicles and partially-filled Jerrycans) and route revenue to optional `CityCorp` owners (`corp:<name>`) or `CityTaxes` (`integrations.citytaxes.route-fuel-to-treasury`). Jerrycans support `Shift + Right-Click` full pours.
- **Smart Alerts, Find & Safe Item Delivery** — concise one-line join alerts (only when tickets, impounds, expiring reg/insurance, or urgent contracts exist), multi-vehicle `/v find` with distance & compass direction, clickable ticket/offer buttons, `/v decline`, and overflow-safe item drops (`giveItemOrDrop`).
- **Configurable Messages** — bundled `messages.yml` (`prefix`, `enable-minimessage` with legacy `&` fallback).
- **Articulated Native Rendering** — `ItemDisplay` rigs, stationary sleep culling, 48-block detail culling, optional ModelEngine blueprints, Floodgate Bedrock fallback, flatbed winch loading (`/v load`/`/v unload`), articulated dump beds (`/v dump`), headlight beams, 3D garage bays (`/v bay`), guided transit routes, and 10Hz MSPT-throttled ambient NPC traffic.
- **Soft-Hooks** — Vault, PlaceholderAPI, ModelEngine, Nexo, WorldGuard, Floodgate, CityPolice, CityCorp, CityTaxes, CityHealth, and MarriagePaper.

## Commands
- `/cv` (`/cityvehicles`, `/v`, `/vehicle`, `/vehicles`) — `<guide|garage|bay|shop [query]|fuel|paint|fx [wrap|none]|cruise [kmh|off]|horn|lock|lights|siren|doors|signal|dump|camera|hood|diagnose|rename|recover|hitch|unhitch|load|unload|share|unshare|shared|plate|contract|tickets|insurance|register|engine|rekey|find [plate]|sell|accept|decline|mechanic|clamp|impound|release|loadprisoner>`
- `/cvgarage` (`/cvg`, `/garage`, `/garages`) — `[open|create|delete|share|unshare|members|rename|transfer|addcar]`
- `/cvfuel` (`/cvgas`, `/fuel`, `/gas`) — `[shop|fill]`
- `/cvadmin` (`/cva`, `/vadmin`, `/vehicleadmin`, `/vehiclesadmin`) — `<spawn|showroom|removeshowroom|givekey|givefx|giveitem|givevoucher|bay|pump|route|road|impoundzone|camera|audit|ticket|migrate|reload|calibrate|generatepack|impound|release|perf|stats>`

### PlaceholderAPI (`%cityvehicles_*%`)
- **Player / Offline:** `owned_count`, `active_count`, `impounded_count`, `garage_limit`, `tickets_count`, `tickets_owed`, `agreements_count`, `riding`
- **Active Vehicle:** `speed`, `gear`, `cruise_speed`, `fuel`, `fuel_max`, `fuel_pct`, `health`, `health_max`, `health_pct`, `engine_health`, `body_health`, `tire_health`, `battery_health`, `name`, `plate`, `template`, `template_id`, `vipfx`, `locked`

## Building from Source
```bash
python3 scripts/build_default_pack.py
./gradlew clean test shadowJar
```
