# CityVehicles (v1.01)

High-performance native `ItemDisplay` & optional ModelEngine vehicle plugin for **Paper 26.3+**.

## Default Fleet (15 Sculpted Vehicles)

All 15 default vehicles ship with custom `128×128` pixel-art atlases, open 3D wheel-well cavities, spinning/steerable wheels, rotating steering wheels, elevated F1 windshield sightlines, dual 16×16 GUI / 32×32 world smart key fobs, RGB body tinting, and **10 GPU-animated VIP FX wraps** (`150` wrap models total).

| ID | Display Name | Inspiration | Category |
| :--- | :--- | :--- | :--- |
| `cv_supercar` | Apex GT Supercar | Lamborghini Huracán / Ferrari 488 GTB | Car |
| `cv_muscle` | V8 Muscle Fastback | 1969 Dodge Charger R/T | Car |
| `cv_sport_coupe` | Turbo Drift Coupe | Nissan Skyline R34 GT-R (RHD) | Car |
| `cv_sedan` | City Touring Sedan | BMW M3 E46 | Car |
| `cv_hatchback` | Compact Hatchback | VW Golf GTI Mk8 | Car |
| `cv_luxury_suv` | Executive Luxury SUV | Mercedes-AMG G63 | Car |
| `cv_pickup` | Utility Pickup Truck | Ford F-150 Raptor | Car |
| `cv_delivery_van` | Cargo Delivery Van | Mercedes Sprinter High-Roof | Car |
| `cv_tow_truck` | Flatbed Tow Truck | Ford F-550 Flatbed Wrecker | Car |
| `cv_box_truck` | Commercial Box Truck | Isuzu NPR Cab-Over | Car |
| `cv_limousine` | Stretch VIP Limousine | Mercedes-Maybach Stretch Limo | Car |
| `cv_sportbike` | Apex Street Sportbike | Ducati Panigale V4 | Bike |
| `cv_garbage_truck` | City Garbage Compactor | Mack LR Rear-Loader | Car |
| `cv_dump_truck` | Heavy 6x6 Dump Truck | Peterbilt 389 6x6 Dump | Car |
| `cv_speedboat` | VIP Offshore Speedboat | Riva Aquarama / Offshore | Boat |

## Key Features
- Articulated native `ItemDisplay` rigs (no entity bloat, stationary sleep culling, 48-block sub-part detail culling, zero sub-part shadows)
- 10 animated VIP FX wraps (`magma`, `inferno`, `frost`, `gold`, `sunset`, `checkmate`, `aurora`, `sakura`, `neon`, `toxic`)
- 3D interactive turntable Garage Bay (`/cv bay`, `/cvadmin bay`)
- Working night headlight beams, physical fuel pumps (`/cvadmin pump`), hybrid physical vehicle keys (`/cvadmin givekey`)
- Opt-in turn-assist camera (`/cv camera`), guided rail/tram routes (`/cvadmin route`), 10Hz MSPT-throttled ambient NPC traffic (`/cvadmin road`)
- Optional Vault, PlaceholderAPI, ModelEngine, Nexo, and WorldGuard soft-hooks

## Commands
- `/vehicles` (`/cv`, `/v`) — `<guide|garage|bay|shop|fuel|paint|fx|horn|lock|lights|siren|doors|camera|rename|recover|hitch|unhitch>`
- `/garage` — `[open|create|delete|share|unshare|members|rename|transfer|addcar]`
- `/fuel` — `[shop|fill]`
- `/cvadmin` — `<spawn|showroom|removeshowroom|givekey|givefx|givevoucher|bay|pump|route|road|migrate|reload|calibrate|impound|release|perf|stats>`

## Resource Pack Installation (`CityVehicles-Pack-1.01.zip`)
- **Nexo**: place `nexo/CityVehicles-Pack.zip` in `plugins/Nexo/pack/external_packs/` (or merge into `plugins/Nexo/pack/`) and run `/nexo reload pack`.
- **ItemsAdder**: copy `itemsadder/cityvehicles/` into `plugins/ItemsAdder/contents/` and run `/iazip`.
- **ModelEngine** (optional): blueprints folder ready at `modelengine/blueprints/`.

## Building from Source
```bash
python3 scripts/build_default_pack.py
./gradlew clean test shadowJar
```
