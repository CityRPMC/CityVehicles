# CityVehicles (v1.18)

High-performance native `ItemDisplay` & optional ModelEngine vehicle plugin for **Paper 26.3+ (Java 25)**.

## Fleet (39 Blockbench Studio Vehicles)

All 39 vehicles ship with seamless pixel-art atlases, curved wheel arches, solid alloy rims, sculpted interiors, custom 16×16 key icons, live RGB tinting, and **11 GPU-animated VIP FX wraps** (`magma`, `inferno`, `frost`, `gold`, `sunset`, `checkmate`, `aurora`, `sakura`, `neon`, `toxic`, `kitty`).

| Category | Vehicles |
| :--- | :--- |
| **Emergency & Service** | `cv_police`, `cv_police_heli`, `cv_ambulance`, `cv_fire_truck`, `cv_taxi`, `cv_city_bus`, `cv_garbage_truck`, `cv_dump_truck`, `cv_tow_truck` |
| **Supercars & Performance** | `cv_lamborghini`, `cv_hypercar`, `cv_supercar`, `cv_porsche`, `cv_sport_coupe`, `cv_kitty_coupe`, `cv_muscle` |
| **Everyday & Luxury** | `cv_sedan`, `cv_luxury_sedan`, `cv_hatchback`, `cv_classic_cruiser`, `cv_luxury_suv`, `cv_gwagon`, `cv_limousine` |
| **Trucks, Utility & Off-Road** | `cv_cybertruck`, `cv_pickup`, `cv_offroad_jeep`, `cv_delivery_van`, `cv_box_truck`, `cv_forklift`, `cv_atv` |
| **Bikes** | `cv_sportbike`, `cv_scooter`, `cv_bicycle` |
| **Aircraft** | `cv_helicopter`, `cv_prop_plane`, `cv_private_jet` |
| **Marine** | `cv_speedboat`, `cv_jetski`, `cv_yacht` |

## Key Features
- **Ownership, Unified Smart Keys & Garages** — owner/shared/spouse/corp-garage access, key generation invalidation (`/v rekey`), personal/shared/`corp:<name>` garages, persistent scaled trunks, favorites, interactive chat search, and zero car stealing.
- **Physics, Flight, Marine & Towing** — realistic land handling, MPH-standardized ActionBar HUD (`FULL` visual fuel bar, `COMPACT`, `MINIMAL`, `OFF`, max-2 prioritized badges), sky ceiling `300`, S-to-descend air control, flatbed winch loading, and driver preferences (`/v prefs`).
- **Minetorio Repairs, Fuel & EV Charging** — dynamic 4-component (`Engine`, `Body`, `Tires`, `Battery`) repairs using Minetorio Spare Parts, unified `GASOLINE` fleet with stocked pumps & partial canisters, battery-powered EV chargers, artist-only paint (`cityvehicles.artist`), and craftable research-gated one-time wraps.
- **Transfers, Rentals & Showrooms** — `/v transfer`, `/v temptransfer <player> <duration>` (`/v recall`, `/v return`, `/v transfers`), park-to-sell `/v forsale` showroom signboards (CityRealty per-plot cap), and CityCorp ChestShop bound-key sales with `TaxMan` revenue splits.
- **Police Enforcement & Public Transit** — physical Nexo wheel clamps, manual citations synced with `CityPolice`, tow consent requests, impound lot rewards, auto prisoner loading, realistic plates + hoverable `/v plates`, cruiser `/v radar`, `CityTravel` + Pl3xMap live bus transit with low-TPS fallback, and verified `CityHealth` crash/pedestrian injury integration (`DiseaseQueue`).
- **Audio & 50-Song OpenNBS Radio** — emergency-only sirens, custom horns, 5 radio stations including OpenNBS hits and Minecraft discs, plus personal radio/engine mutes.
- **Ops, Migrations & Diagnostics** — async WAL SQLite with `schema_version` tracking, online `/cvadmin backup`, read-only `/cvadmin migrate --dry-run`, 3-state `/cvadmin doctor`, CityRP hex `messages.yml`, unified command registry, and paginated `/v help`.

## Commands
- `/cv` (`/v`, `/vehicle`, `/vehicles`, `/cityvehicles`) — Run `/v help` for permission-filtered paginated help.
- `/cvgarage` (`/cvg`, `/garage`, `/garages`) — `[open|create|delete|share|unshare|members|rename|transfer|addcar]`
- `/cvfuel` (`/cvgas`, `/fuel`, `/gas`) — Admin-only `[shop|fill]`
- `/cvadmin` (`/cva`, `/vadmin`, `/vehicleadmin`, `/vehiclesadmin`) — `<spawn|showroom|removeshowroom|givekey|givefx|giveitem|givevoucher|bay|pump|charger|route|road|impoundzone|camera|audit|ticket|migrate [--dry-run]|reload|impound|release|perf|stats|doctor|backup>`

## Documentation
- [Permissions & LuckPerms Guide](docs/PERMISSIONS.md)
- [PlaceholderAPI Reference (`%cityvehicles_*%`)](docs/PLACEHOLDERS.md)
- [Custom Models Guide](docs/CUSTOM_MODELS.md)
- [VehiclesPlus Cutover & Rollback Checklist](docs/CUTOVER_CHECKLIST.md)

## Building from Source
Requires **Java 25** (and **Python 3.10+** stdlib only to rebuild the resource pack).
```bash
# Optional: rebuild src/main/resources/pack/CityVehicles-Pack.zip
./gradlew buildResourcePack

./gradlew clean test shadowJar
```
