# CityVehicles

High-performance native `ItemDisplay` and optional ModelEngine 3D vehicle plugin for **Paper 26.3+ (Java 25)**.

CityVehicles ships **69** Blockbench studio vehicles with pixel-art atlases, live RGB paint tinting, 9 wheel rim finishes, custom 16x16 key icons, and 11 GPU-animated VIP FX wraps (`magma`, `inferno`, `frost`, `gold`, `sunset`, `checkmate`, `aurora`, `sakura`, `neon`, `toxic`, `kitty`).

## Fleet (69 Blockbench Studio Vehicles)

| Category | Count | Vehicles |
| :--- | :---: | :--- |
| **Emergency & Municipal** | 9 | `cv_police`, `cv_police_heli`, `cv_ambulance`, `cv_fire_truck`, `cv_taxi`, `cv_city_bus`, `cv_garbage_truck`, `cv_dump_truck`, `cv_tow_truck` |
| **Supercars & Track** | 7 | `cv_lamborghini`, `cv_hypercar`, `cv_supercar`, `cv_porsche`, `cv_countach`, `cv_r8`, `cv_corwet` |
| **Sports, Classics & JDM** | 12 | `cv_sport_coupe`, `cv_kitty_coupe`, `cv_muscle`, `cv_larper_srt`, `cv_contester`, `cv_m4`, `cv_e30`, `cv_190e`, `cv_wrx`, `cv_skyview`, `cv_classic_cruiser`, `cv_lowrider` |
| **Sedans, Hatchbacks & Luxury** | 12 | `cv_sedan`, `cv_luxury_sedan`, `cv_hatchback`, `cv_civil`, `cv_crayola`, `cv_bionic5`, `cv_geneva`, `cv_centre`, `cv_panorama`, `cv_tycoon_ev`, `cv_mini_goober`, `cv_limousine` |
| **SUVs, Trucks & Off-Road** | 11 | `cv_gwagon`, `cv_luxury_suv`, `cv_paprika`, `cv_uranus`, `cv_explorer`, `cv_4crawler`, `cv_bummer_ev`, `cv_cybertruck`, `cv_pickup`, `cv_raptor`, `cv_offroad_jeep` |
| **Commercial & Heavy Utility** | 5 | `cv_delivery_van`, `cv_box_truck`, `cv_forklift`, `cv_keybox`, `cv_atv` |
| **Motorcycles & Bikes** | 4 | `cv_sportbike`, `cv_fatboy`, `cv_scooter`, `cv_bicycle` |
| **Aircraft** | 5 | `cv_helicopter`, `cv_prop_plane`, `cv_biplane`, `cv_private_jet`, `cv_vestra` |
| **Marine** | 4 | `cv_speedboat`, `cv_jetski`, `cv_yacht`, `cv_minisub` |

## Key Features

- **Ownership, Smart Keys & Garages:** Owner, shared-driver, optional spouse, and corporate garage access with key generation invalidation (`/v rekey`), personal/shared/`corp:<name>` garages, persistent scaled trunks, favorites, and interactive chat search.
- **Physics, Flight, Marine & Towing:** Ground handling with full-block climbing, MPH-standardized ActionBar HUD (`FULL`, `COMPACT`, `MINIMAL`, `OFF`), flight altitude limits (default `Y=300`) with S-to-descend control, marine physics, flatbed winch loading, and driver preferences (`/v prefs`).
- **Fuel Pumps, EV Chargers & Repairs:** Stocked gas pumps with partial jerrycans, battery-powered EV chargers, dynamic 4-component (`Engine`, `Body`, `Tires`, `Battery`) repairs, mechanic bonuses, and resource-based performance and armor upgrades (up to Tier 3 bulletproof glass and run-flat tires).
- **Transfers, Rentals & Showrooms:** Permanent transfers (`/v transfer`), timed rentals (`/v temptransfer <player> <duration>`, `/v recall`, `/v return`, `/v transfers`), and park-to-sell `/v forsale` showroom signboards.
- **Police Enforcement & Transit:** Physical wheel clamps, manual citations, tow consent requests, impound drop-off payouts, prisoner loading, license plate lookups (`/v plates`), cruiser speed radar (`/v radar`), and live bus transit with low-TPS fallback.
- **Audio & Radio:** Emergency sirens, custom horns, standalone `.nbs` and vanilla music disc car radio (drop extra `.nbs` files into `plugins/CityVehicles/radio/`), plus automatic sync when `CityRadio` is installed.
- **Storage & Ops:** Async WAL SQLite with `schema_version` tracking, online `/cvadmin backup`, legacy `/cvadmin migrate --dry-run`, 3-state `/cvadmin doctor`, customizable `messages.yml`, and paginated `/v help`.

## Installation & Standalone Setup

1. Download `CityVehicles-1.20.8.jar` from the [latest release](https://github.com/CityRPMC/CityVehicles/releases/latest) and place it in your Paper `26.3+` server's `plugins/` folder (requires **Java 25**).
2. **Resource Pack:**
   - If **Nexo** is installed, `CityVehicles-Pack.zip` is automatically copied into `plugins/Nexo/pack/external_packs/` on startup. Run `/nexo reload pack` to rebuild and serve it.
   - Without Nexo, download `CityVehicles-Pack.zip` from the release and merge or host it as your server resource pack.
3. Start the server once to generate `plugins/CityVehicles/config.yml`, `messages.yml`, and `data.db`.

### Standalone Server Configuration (Without Minetorio)

By default, `config.yml` is tuned for crafting-driven economies with `Minetorio` installed. On a standalone server, adjust these settings in `plugins/CityVehicles/config.yml`:

```yaml
dealership:
  gui-buying-enabled: true

economy:
  gui-sell-enabled: true

fuel:
  require-minetorio-gasoline: false

ev-charger:
  require-minetorio-battery-below: false

wraps:
  require-consumable-item: false

repair:
  allow-gui-instant-service: true

upgrades:
  recipes:
    speed:
      - "REDSTONE_BLOCK:2"
      - "GOLD_BLOCK:2"
      - "GUNPOWDER:8"
    acceleration:
      - "GOLD_BLOCK:2"
      - "LAPIS_BLOCK:2"
      - "GUNPOWDER:8"
    fuel_tank:
      - "IRON_BLOCK:4"
      - "REDSTONE_BLOCK:2"
      - "RESIN_BLOCK:2"
    handling:
      - "RESIN_BLOCK:3"
      - "LAPIS_BLOCK:2"
      - "EMERALD_BLOCK:2"
    armor_tier_1:
      - "IRON_BLOCK:4"
      - "RESIN_BLOCK:2"
    armor_tier_2:
      - "IRON_BLOCK:8"
      - "EMERALD_BLOCK:2"
      - "RESIN_BLOCK:4"
    armor_tier_3:
      - "NETHERITE_BLOCK:2"
      - "EMERALD_BLOCK:4"
      - "GOLD_BLOCK:4"
```

### Optional Soft Dependencies

- **General:** `Vault`, `Nexo`, `ModelEngine`, `PlaceholderAPI`, `WorldGuard`, `Pl3xMap`, `WeaponMechanics`, `floodgate`
- **CityRP Ecosystem Bridges:** `CityRadio`, `CityArmory`, `CityPolice`, `CityTaxes`, `CityHealth`, `CityRealty`, `CityTravel`, `CityCorp`, `MarriagePaper`, `Minetorio`

## Commands

- `/cv` (`/v`, `/vehicle`, `/vehicles`, `/cityvehicles`) — Run `/v help` for permission-filtered paginated help.
- `/cvgarage` (`/cvg`, `/garage`, `/garages`) — `[open|create|delete|share|unshare|members|rename|transfer|addcar]`
- `/cvfuel` (`/cvgas`, `/fuel`, `/gas`) — Admin-only `[shop|fill]`
- `/cvadmin` (`/cva`, `/vadmin`, `/vehicleadmin`, `/vehiclesadmin`) — `<spawn|showroom|removeshowroom|givekey|givefx|giveitem|givevoucher|bay|pump|charger|route|road|impoundzone|camera|audit|ticket|migrate [--dry-run]|reload|impound|release|perf|stats|doctor|backup>`

## Documentation

- [Permissions & LuckPerms Guide](docs/PERMISSIONS.md)
- [PlaceholderAPI Reference (`%cityvehicles_*%`)](docs/PLACEHOLDERS.md)
- [Custom Models & Rims Guide](docs/CUSTOM_MODELS.md)
- [Nexo Wheel Clamp Item Example](docs/nexo_wheel_clamp.yml)

## Building from Source

Requires **Java 25** (and **Python 3.10+** with Pillow only if rebuilding the resource pack from `assets_bbmodel/`).

```bash
# Optional: rebuild src/main/resources/pack/CityVehicles-Pack.zip
./gradlew buildResourcePack

# Run all unit tests and build the Shadow JAR
./gradlew clean test shadowJar
```

## License

This repository uses a dual license:

- **Source Code & Build Scripts:** Licensed under the **GNU Affero General Public License v3.0 (GNU AGPLv3)**. See [LICENSE](LICENSE).
- **3D Models, Textures & Resource Pack Assets:** All Blockbench models, textures, item definitions, and pack archives under `assets_bbmodel/`, `src/main/resources/pack/`, and `src/main/resources/vehiclesplus/` are licensed under **Creative Commons Attribution-NonCommercial-ShareAlike 4.0 International (CC BY-NC-SA 4.0)**. See [LICENSE-ASSETS.md](LICENSE-ASSETS.md).
