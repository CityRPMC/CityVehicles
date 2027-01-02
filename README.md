# CityVehicles

3D vehicle plugin for Paper 26.3+ (Java 25) built on native `ItemDisplay` entities, with optional ModelEngine R4 support.

Includes 69 vehicle models, paint and wheel rim customization, animated wraps, garages, fuel and EV charging, component damage and repairs, towing, and police tools.

## Included Vehicles (69)

| Category | Count | Vehicles |
| :--- | :---: | :--- |
| **Emergency and Municipal** | 9 | `cv_police`, `cv_police_heli`, `cv_ambulance`, `cv_fire_truck`, `cv_taxi`, `cv_city_bus`, `cv_garbage_truck`, `cv_dump_truck`, `cv_tow_truck` |
| **Supercars and Track** | 7 | `cv_lamborghini`, `cv_hypercar`, `cv_supercar`, `cv_porsche`, `cv_countach`, `cv_r8`, `cv_corwet` |
| **Sports, Classics, and JDM** | 12 | `cv_sport_coupe`, `cv_kitty_coupe`, `cv_muscle`, `cv_larper_srt`, `cv_contester`, `cv_m4`, `cv_e30`, `cv_190e`, `cv_wrx`, `cv_skyview`, `cv_classic_cruiser`, `cv_lowrider` |
| **Sedans, Hatchbacks, and Luxury** | 12 | `cv_sedan`, `cv_luxury_sedan`, `cv_hatchback`, `cv_civil`, `cv_crayola`, `cv_bionic5`, `cv_geneva`, `cv_centre`, `cv_panorama`, `cv_tycoon_ev`, `cv_mini_goober`, `cv_limousine` |
| **SUVs, Trucks, and Off-Road** | 11 | `cv_gwagon`, `cv_luxury_suv`, `cv_paprika`, `cv_uranus`, `cv_explorer`, `cv_4crawler`, `cv_bummer_ev`, `cv_cybertruck`, `cv_pickup`, `cv_raptor`, `cv_offroad_jeep` |
| **Commercial and Utility** | 5 | `cv_delivery_van`, `cv_box_truck`, `cv_forklift`, `cv_keybox`, `cv_atv` |
| **Motorcycles and Bikes** | 4 | `cv_sportbike`, `cv_fatboy`, `cv_scooter`, `cv_bicycle` |
| **Aircraft** | 5 | `cv_helicopter`, `cv_prop_plane`, `cv_biplane`, `cv_private_jet`, `cv_vestra` |
| **Marine** | 4 | `cv_speedboat`, `cv_jetski`, `cv_yacht`, `cv_minisub` |

## Overview

- **Garages and keys:** Personal, shared, and corporate (`corp:<name>`) garages, physical vehicle keys (`/v rekey` invalidates lost copies), shared drivers, trunks, permanent transfers (`/v transfer`), timed rentals (`/v temptransfer`), and `/v forsale` showroom listings.
- **Driving, aircraft, and boats:** Cars, bikes, planes, helicopters, boats, and a submarine. Speeds and odometers use MPH and miles. Includes cruise control, turn signals, headlights, and per-player HUD/audio settings (`/v prefs`).
- **Fuel, repairs, and upgrades:** Physical gas pumps, jerrycans, and EV chargers. Damage tracks engine, body, tires, and battery separately. Anyone can repair up to 50% condition; mechanics repair twice as fast up to 100% and can install performance upgrades and bulletproof armor (up to Tier 3 with run-flat tires).
- **Police, towing, and transit:** Wheel clamps, citations, plate lookups (`/v plates`), speed radar (`/v radar`), tow hitches, flatbed loading, impound lots, and bus routes.
- **Car radio:** Plays `.nbs` tracks from `plugins/CityVehicles/radio/` and vanilla music discs, or syncs with `CityRadio` when installed.
- **Storage and admin tools:** SQLite database (`data.db`), online backups (`/cvadmin backup`), VehiclesPlus migration (`/cvadmin migrate --dry-run`), and config/hook checks (`/cvadmin doctor`).

## Installation

1. Download `CityVehicles-<version>.jar` from the [latest release](https://github.com/CityRPMC/CityVehicles/releases/latest) and put it in your Paper `26.3+` server's `plugins/` folder (requires Java 25).
2. **Resource pack:**
   - If Nexo is installed, `CityVehicles-Pack.zip` is copied to `plugins/Nexo/pack/external_packs/` on startup. Run `/nexo reload pack` to rebuild and serve it.
   - Without Nexo, download `CityVehicles-Pack.zip` from the release and merge or host it as your server resource pack.
3. Start the server once to generate `plugins/CityVehicles/config.yml`, `messages.yml`, and `data.db`.

### Using CityVehicles Without Minetorio

The default config assumes items like keys, gasoline, batteries, and spare parts come from Minetorio. If you run CityVehicles on its own, change these options in `plugins/CityVehicles/config.yml`:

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

### Soft Dependencies

- **Third-party plugins:** `Vault`, `Nexo`, `ModelEngine`, `PlaceholderAPI`, `WorldGuard`, `Pl3xMap`, `WeaponMechanics`, `floodgate`
- **CityRP plugins:** `CityRadio`, `CityArmory`, `CityPolice`, `CityTaxes`, `CityHealth`, `CityRealty`, `CityTravel`, `CityCorp`, `MarriagePaper`, `Minetorio`

## Commands

- `/cv` (`/v`, `/vehicle`, `/vehicles`, `/cityvehicles`): Main player command. Run `/v help` for available subcommands.
- `/cvgarage` (`/cvg`, `/garage`, `/garages`): `[open|create|delete|share|unshare|members|rename|transfer|addcar]`
- `/cvfuel` (`/cvgas`, `/fuel`, `/gas`): Admin fuel menu and refill command (`[shop|fill]`).
- `/cvadmin` (`/cva`, `/vadmin`, `/vehicleadmin`, `/vehiclesadmin`): `<spawn|showroom|removeshowroom|givekey|givefx|giveitem|givevoucher|bay|pump|charger|route|road|impoundzone|camera|audit|ticket|migrate [--dry-run]|reload|impound|release|perf|stats|doctor|backup>`

## Documentation

- [Permissions and LuckPerms Setup](docs/PERMISSIONS.md)
- [PlaceholderAPI Reference](docs/PLACEHOLDERS.md)
- [Custom Vehicles and Wheel Rims](docs/CUSTOM_MODELS.md)
- [Nexo Wheel Clamp Item Example](docs/nexo_wheel_clamp.yml)

## Building

Requires Java 25. Rebuilding the resource pack from `assets_bbmodel/` also requires Python 3.10+ with Pillow.

```bash
# Optional: rebuild src/main/resources/pack/CityVehicles-Pack.zip
./gradlew buildResourcePack

# Run unit tests and build the plugin JAR
./gradlew clean test shadowJar
```

## License

- **Code and build scripts:** GNU Affero General Public License v3.0 (AGPLv3). See [LICENSE](LICENSE).
- **Models, textures, and resource pack:** Creative Commons Attribution-NonCommercial-ShareAlike 4.0 International (CC BY-NC-SA 4.0), covering `assets_bbmodel/`, `src/main/resources/pack/`, and `src/main/resources/vehiclesplus/`. See [LICENSE-ASSETS.md](LICENSE-ASSETS.md).
