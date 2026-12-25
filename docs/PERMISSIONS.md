# CityVehicles — Permissions & LuckPerms Guide

Every active permission node in `plugin.yml` and `CityPermissions.java` is documented below. All dead legacy nodes (`fuel`, `rent`, `lease`, `tow.repo`, `corp.*`, `mechanic.*`, `police.siren`) have been removed.

## Precedence Order (Per-Vehicle Checks)
From highest to lowest priority:
1. `cityvehicles.admin` — full bypass
2. Explicit template node: `cityvehicles.<action>.<template_id>` (e.g. `cityvehicles.ride.cv_kitty_coupe`)
3. Role group node: `cityvehicles.<action>.<roleGroup>` (`police`, `fire`, `hospital`, `transit` — **isolated** from `*` wildcards)
4. Category node: `cityvehicles.<action>.<category>` (`car`, `bike`, `aircraft`, `boat`)
5. Wildcard node: `cityvehicles.<action>.*` (`buy`, `spawn`, `ride`, `tune`)

Numeric limits pick the **highest** positive integer granted:
- `cityvehicles.active.<n>` — max active vehicles spawned simultaneously (default `2`)
- `cityvehicles.garage.limit.<n>` — max owned vehicles stored in garages (default `10`)

---

## Permission Reference

| Node | Default | Effect |
| :--- | :---: | :--- |
| `cityvehicles.admin` | `op` | Full access to `/cvadmin` and all overrides |
| `cityvehicles.use` | `true` | Base `/cv` commands and vehicle interactions |
| `cityvehicles.dealership` | `true` | Open `/v shop` Vehicle Dealership / Catalog |
| `cityvehicles.garage` | `true` | Open `/cvgarage` and manage personal garages |
| `cityvehicles.garage.share` | `true` | Create shared garages and invite members |
| `cityvehicles.transfer` | `true` | Use `/v transfer` and `/v temptransfer` |
| `cityvehicles.showroom` | `true` | List park-to-sell showrooms with `/v forsale` |
| `cityvehicles.pump.manage` | `true` | Configure price, corp payout, trust & free toggle on owned/trusted Gas Pumps (`/v pump`) |
| `cityvehicles.charger.manage` | `true` | Configure price, corp payout, trust & free toggle on owned/trusted EV Chargers (`/v charger`) |
| `cityvehicles.bay` | `true` | Open the Virtual 3D Studio / Garage Bay preview (`/v bay`) |
| `cityvehicles.plate.lookup` | `op` | Run `/v plate <PLATE>` lookups without granting full `cityvehicles.police` |
| `cityvehicles.active.2` | `true` | Default active spawn cap (`cityvehicles.active.<n>`) |
| `cityvehicles.garage.limit.10` | `true` | Default garage cap (`cityvehicles.garage.limit.<n>`) |
| `cityvehicles.buy.*` / `spawn.*` / `ride.*` / `tune.*` | `true` | Civilian vehicle wildcards (does **not** grant role fleets) |
| `cityvehicles.buy/spawn/ride/tune.<car\|bike\|aircraft\|boat>` | `op` | Category license nodes (for LuckPerms licensing overrides) |
| `cityvehicles.buy/spawn/ride/tune.<police\|fire\|hospital\|transit>` | `op` | Emergency & transit fleet role groups |
| `cityvehicles.artist` (`cityvehicles.paint` alias) | `op` | Repaint unlocked vehicles via `/v paint`, Garage, or Spray Gun |
| `cityvehicles.plate.custom` | `op` | Set custom vanity plates via `/v plate set` |
| `cityvehicles.mechanic` | `op` | `/v mechanic` workshop, 2× repair speed, -25% parts cost |
| `cityvehicles.tow` | `op` | Tow hitch/unhitch (`/v hitch`, `/v unhitch`) — role-assigned |
| `cityvehicles.tow.flatbed` | `op` | Flatbed winch loading (`/v load`, `/v unload`) — role-assigned |
| `cityvehicles.tow.impound_dropoff` | `op` | Earn payouts for dropping towed cars at impound lots |
| `cityvehicles.police` | `op` | Base police role (also synced with `CityPolice`) |
| `cityvehicles.police.impound` | `op` | `/v impound` |
| `cityvehicles.police.release` | `op` | `/v release` |
| `cityvehicles.police.clamp` | `op` | `/v clamp` (physical Nexo wheel clamps) |
| `cityvehicles.police.plate` | `op` | `/v plate <PLATE>` lookup |
| `cityvehicles.police.ticket` | `op` | `/v ticket` / `/v cite` manual citations |
| `cityvehicles.police.radar` | `op` | `/v radar` cruiser speed radar |
| `cityvehicles.vipfx.*` | `op` | Access all 11 GPU-animated VIP FX wraps |
| `cityvehicles.wrap.research.<id>` | `false` | Individual Minetorio wrap research unlock (`magma`, `inferno`, `frost`, `gold`, `sunset`, `checkmate`, `aurora`, `sakura`, `neon`, `toxic`, `kitty`) |

---

## Copy-Paste LuckPerms Group Setup

### `default` (Citizen)
```text
/lp group default permission set cityvehicles.use true
/lp group default permission set cityvehicles.dealership true
/lp group default permission set cityvehicles.garage true
/lp group default permission set cityvehicles.garage.share true
/lp group default permission set cityvehicles.transfer true
/lp group default permission set cityvehicles.showroom true
/lp group default permission set cityvehicles.pump.manage true
/lp group default permission set cityvehicles.charger.manage true
/lp group default permission set cityvehicles.bay true
/lp group default permission set cityvehicles.active.2 true
/lp group default permission set cityvehicles.garage.limit.10 true
/lp group default permission set cityvehicles.buy.* true
/lp group default permission set cityvehicles.spawn.* true
/lp group default permission set cityvehicles.ride.* true
/lp group default permission set cityvehicles.tune.* true
```

### `vip` (Example Supporter Tier)
```text
/lp group vip permission set cityvehicles.active.4 true
/lp group vip permission set cityvehicles.garage.limit.25 true
/lp group vip permission set cityvehicles.plate.custom true
```

### `artist` (Automotive Painter)
```text
/lp group artist permission set cityvehicles.artist true
```

### `tow` (Tow Driver)
```text
/lp group tow permission set cityvehicles.tow true
/lp group tow permission set cityvehicles.tow.flatbed true
/lp group tow permission set cityvehicles.tow.impound_dropoff true
```

### `mechanic`
```text
/lp group mechanic permission set cityvehicles.mechanic true
```

### `police`
```text
/lp group police permission set cityvehicles.police true
/lp group police permission set cityvehicles.buy.police true
/lp group police permission set cityvehicles.spawn.police true
/lp group police permission set cityvehicles.ride.police true
/lp group police permission set cityvehicles.tune.police true
/lp group police permission set cityvehicles.police.impound true
/lp group police permission set cityvehicles.police.release true
/lp group police permission set cityvehicles.police.clamp true
/lp group police permission set cityvehicles.police.plate true
/lp group police permission set cityvehicles.police.ticket true
/lp group police permission set cityvehicles.police.radar true
```

### `fire`
```text
/lp group fire permission set cityvehicles.buy.fire true
/lp group fire permission set cityvehicles.spawn.fire true
/lp group fire permission set cityvehicles.ride.fire true
/lp group fire permission set cityvehicles.tune.fire true
```

### `ems` / `hospital`
```text
/lp group ems permission set cityvehicles.buy.hospital true
/lp group ems permission set cityvehicles.spawn.hospital true
/lp group ems permission set cityvehicles.ride.hospital true
/lp group ems permission set cityvehicles.tune.hospital true
```

### `transit`
```text
/lp group transit permission set cityvehicles.buy.transit true
/lp group transit permission set cityvehicles.spawn.transit true
/lp group transit permission set cityvehicles.ride.transit true
/lp group transit permission set cityvehicles.tune.transit true
```

### Optional Licenses (`pilot` / `captain`)
If you negate `cityvehicles.ride.aircraft` or `cityvehicles.ride.boat` on `default`, grant them selectively via license groups:
```text
/lp group default permission set cityvehicles.ride.aircraft false
/lp group pilot permission set cityvehicles.ride.aircraft true
/lp group default permission set cityvehicles.ride.boat false
/lp group captain permission set cityvehicles.ride.boat true
```

### `admin`
```text
/lp group admin permission set cityvehicles.admin true
```

### Optional Standalone Plate Lookup (e.g. DMV / Clerk / Investigator)
```text
/lp group dmv permission set cityvehicles.plate.lookup true
```
