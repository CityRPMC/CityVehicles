# CityVehicles — PlaceholderAPI Reference

All placeholders are registered under the `cityvehicles` identifier when **PlaceholderAPI** is installed.
Speed and distance values are standardized to **MPH / miles**.

## Player & Garage Placeholders
Works for both online and offline players (except `riding`).

| Placeholder | Example Output | Description |
| :--- | :---: | :--- |
| `%cityvehicles_owned_count%` | `4` | Total vehicles owned by the player |
| `%cityvehicles_active_count%` | `1` | Player's currently spawned active vehicles |
| `%cityvehicles_impounded_count%` | `0` | Player's currently impounded vehicles |
| `%cityvehicles_garage_limit%` | `10` / `Unlimited` | Effective garage capacity from LuckPerms |
| `%cityvehicles_tickets_count%` | `2` | Unpaid ticket count |
| `%cityvehicles_tickets_owed%` | `450.00` | Total unpaid ticket balance |
| `%cityvehicles_rentals_count%` | `1` | Active temp rentals/transfers (aliases: `transfers_count`, `agreements_count`) |
| `%cityvehicles_speed_unit%` | `mph` | Standardized speed unit label |
| `%cityvehicles_hud_mode%` | `FULL` | Player's ActionBar HUD mode (`FULL`, `COMPACT`, `MINIMAL`, `OFF`) |
| `%cityvehicles_riding%` | `true` / `false` | Whether the player is seated in a vehicle |

## Riding Vehicle Telemetry (Online)

| Placeholder | Empty Fallback | Description |
| :--- | :---: | :--- |
| `%cityvehicles_speed%` | `0` | Current speed in **MPH** (aliases: `speed_mph`, `speed_preferred`) |
| `%cityvehicles_cruise_speed%` | `0` | Cruise control target in **MPH** (alias: `cruise_speed_mph`) |
| `%cityvehicles_odometer%` | `0.0` | Vehicle odometer in **miles** (alias: `odometer_mi`) |
| `%cityvehicles_gear%` | `-` | Active gear (`P`, `R`, `N`, `D1`–`D5`) |
| `%cityvehicles_fuel%` | `-` | Current fuel/battery level (liters) |
| `%cityvehicles_fuel_max%` | `0` | Effective tank/battery capacity (liters) |
| `%cityvehicles_fuel_pct%` | `0` | Fuel/battery percentage (`0`–`100`) |
| `%cityvehicles_health%` | `0` | Overall vehicle HP |
| `%cityvehicles_health_max%` | `0` | Max vehicle HP |
| `%cityvehicles_health_pct%` | `0` | Overall HP percentage (`0`–`100`) |
| `%cityvehicles_engine_health%` | `0` | Engine subsystem health (`0`–`100`) |
| `%cityvehicles_body_health%` | `0` | Body subsystem health (`0`–`100`) |
| `%cityvehicles_tire_health%` | `0` | Tire subsystem health (`0`–`100`) |
| `%cityvehicles_battery_health%` | `0` | Battery subsystem health (`0`–`100`) |

## Vehicle Identity, Styling & Status (Online)

| Placeholder | Empty Fallback | Description |
| :--- | :---: | :--- |
| `%cityvehicles_name%` | `-` | Custom name (or model display name) |
| `%cityvehicles_template%` | `-` | Model display name |
| `%cityvehicles_template_id%` | `-` | Model template ID (e.g. `cv_kitty_coupe`) |
| `%cityvehicles_plate%` | `-` | License plate string |
| `%cityvehicles_plate_style%` | `-` | 3D license plate theme name |
| `%cityvehicles_vipfx%` | `None` | Active VIP FX wrap name |
| `%cityvehicles_underglow%` | `Off` | Active RGB/Rainbow underglow preset |
| `%cityvehicles_locked%` | `false` | Whether vehicle doors are locked |
| `%cityvehicles_clamped%` | `false` | Whether a police wheel clamp is attached |

## Example Scoreboard Line
```yaml
- "&bSpeed: &f%cityvehicles_speed% mph &7| &6%cityvehicles_fuel_pct%% fuel"
- "&7Garage: &f%cityvehicles_owned_count%/%cityvehicles_garage_limit% &7| &cTickets: &f$%cityvehicles_tickets_owed%"
```
