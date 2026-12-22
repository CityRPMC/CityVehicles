# CityVehicles (v1.10)

High-performance native `ItemDisplay` & optional ModelEngine vehicle plugin for **Paper 26.3+**.

## Production Fleet (22 Smooth v2 Vehicles)

All 22 default vehicles ship with **`256×256` seamless borderless pixel-art atlases**, flush 5-segment curved wheel arches, solid octagonal alloy rims, sculpted realistic interiors, elevated F1 windshield sightlines, dual 16×16 GUI / 32×32 world smart key fobs, RGB body tinting, zero coplanar Z-fighting (`ZFIGHT=0 OOB=0 BAD_ANGLE=0`), and **10 GPU-animated VIP FX wraps** (`220` wrap models total).

| ID | Display Name | Inspiration | Category |
| :--- | :--- | :--- | :--- |
| `cv_police` | Police Interceptor Cruiser | Patrol Cruiser (role: `police`, red/blue lightbar) | Car |
| `cv_ambulance` | City EMS Ambulance | EMS Rescue Box (role: `hospital`, red/blue lightbar) | Car |
| `cv_fire_truck` | City Fire Engine | Fire Pumper (role: `fire`, red/blue lightbar, ladder) | Car |
| `cv_taxi` | Yellow City Taxi | Classic Checker Cab (illuminated roof sign) | Car |
| `cv_city_bus` | City Transit Bus | Low-Floor Transit Bus (role: `transit`, 8 seats) | Car |
| `cv_lamborghini` | Lamborghini Aventador SVJ | Lamborghini Aventador SVJ | Car |
| `cv_cybertruck` | Tesla Cybertruck | Tesla Cybertruck Cyberbeast | Car |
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
- **True-to-life proportional scaling** (`1.65` sportbike → `1.75` hatchback → `1.95–2.0` cars → `2.25–2.35` SUV/pickup/van → `2.45` limo/boat → `2.75–2.85` heavy trucks → **`3.10` flatbed tow truck**)
- **On-deck flatbed winch loading** (`/cv load` / `/cv unload` winches cars smoothly up the ramp onto `cv_tow_truck` and locks them to the deck)
- **Articulated tilting dump bed** (`/cv dump` raises/lowers `cv_dump_truck`'s rear-hinged bed up to 38°)
- **Vanilla Minecraft sound profiles** (MTVehicles-style built-in startup, idle, driving, drift screech, winch chain, hydraulic piston, blinker clicks & air horns)
- **Brake lights & turn signals** (`/cv signal <left|right|hazard|off>` + rear braking lights)
- **Dealership 60s test drives** (Right-Click any vehicle in `/cv shop`) & **player-to-player title sales** (`/cv sell <player> <price>` / `/cv accept`)
- Articulated native `ItemDisplay` rigs (stationary sleep culling, 48-block sub-part detail culling, zero sub-part shadows)
- 10 animated VIP FX wraps (`magma`, `inferno`, `frost`, `gold`, `sunset`, `checkmate`, `aurora`, `sakura`, `neon`, `toxic`)
- 3D interactive turntable Garage Bay (`/cv bay`, `/cvadmin bay`)
- Working night headlight beams, physical fuel pumps (`/cvadmin pump`), hybrid physical vehicle keys (`/cvadmin givekey`)
- Opt-in turn-assist camera (`/cv camera`), guided rail/tram routes (`/cvadmin route`), 10Hz MSPT-throttled ambient NPC traffic (`/cvadmin road`)
- Optional Vault, PlaceholderAPI, ModelEngine, Nexo, and WorldGuard soft-hooks

## Commands (Soft-Launch Isolated)
- `/cv` (`/cityvehicles`) — `<guide|garage|bay|shop|fuel|paint|fx|horn|lock|lights|siren|doors|signal|dump|camera|rename|recover|hitch|unhitch|load|unload|sell|accept>`
- `/cvgarage` (`/cvg`) — `[open|create|delete|share|unshare|members|rename|transfer|addcar]`
- `/cvfuel` (`/cvgas`) — `[shop|fill]`
- `/cvadmin` (`/cva`) — `<spawn|showroom|removeshowroom|givekey|givefx|givevoucher|bay|pump|route|road|migrate|reload|calibrate|impound|release|perf|stats>`

## Production Guardrails (v1.10)
- **Soft-launch safe:** Runs cleanly alongside VehiclesPlus with zero command collisions (`/cv`, `/cvgarage`, `/cvfuel`, `/cvadmin`) and `auto-migrate-vehiclesplus: false`.
- **Bedrock (Geyser/Floodgate) fallback:** Automatically swaps multi-part Java `ItemDisplay` rigs to a single clean fallback visual for Floodgate players.
- **Active limits & auto-return:** Default `2` active vehicles per player (override via `cityvehicles.active.<n>`) and `30`-minute idle auto-return to garage.
- **WorldGuard flags:** `cv-allow-vehicles`, `cityvehicles-spawn`, and `cityvehicles-drive`.
- **High-speed crash damage (anti-VDM):** Vehicle durability damage activates on impacts `> 45 km/h`; pedestrian trample damage and destructive engine fires stay off.

## Resource Pack Installation (`CityVehicles-Pack-1.04.zip`)
- **Nexo**: place `nexo/CityVehicles-Pack.zip` in `plugins/Nexo/pack/external_packs/` (or merge into `plugins/Nexo/pack/`) and run `/nexo reload pack`.
- **ItemsAdder**: copy `itemsadder/cityvehicles/` into `plugins/ItemsAdder/contents/` and run `/iazip`.
- **ModelEngine** (optional): blueprints folder ready at `modelengine/blueprints/`.

## Building from Source
```bash
python3 scripts/build_default_pack.py
./gradlew clean test shadowJar
```
