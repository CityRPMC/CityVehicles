# Adding Custom Vehicles & Rims to CityVehicles

CityVehicles ships 39 native Blockbench studio vehicles and 9 curated wheel rim finishes out of the box, and supports adding your own custom vehicles and rims without modifying the plugin JAR.

## 1. Adding a Custom Native `ItemDisplay` Vehicle

1. Drop your Minecraft resource pack models into your server pack (Nexo / ItemsAdder / vanilla resource pack).
   - Provide a `body` model and optional `body_tint` model (with `tintindex: 0` on paintable faces and `minecraft:dye` tint in its item definition) to support `/v paint` and VIP FX wraps.
   - Provide `wheel_fl`, `wheel_fr`, `wheel_rl`, `wheel_rr` models centered around `[8, 8, 8]` so steering and rolling pivot accurately.
   - Optional: provide `wheel_*_tint` models with `tintindex: 0` on spoke/alloy faces (`rim_*`) only so players can swap rim finishes without tinting the rubber tire.
2. Copy `plugins/CityVehicles/vehicles/example-native-car.hjson.example` to `plugins/CityVehicles/vehicles/<your_id>.hjson`.
3. Update `id`, `displayName`, `typeId`, `hitbox`, `parts` (seats), and `rig.parts` item model keys and offsets (in meters: `x` = left/right, `y` = up, `z` = forward).
4. Run `/vadmin reload` to register the new vehicle live.

## 2. Adding Custom Wheel Rims

Drop a `.hjson` file into `plugins/CityVehicles/rims/<rim_id>.hjson`:

```hjson
{
  id: "electric_blue"
  displayName: "Electric Blue"
  skin: {
    material: LEATHER_CHESTPLATE
    custommodeldata: 1
    color: {
      red: 36
      green: 160
      blue: 255
    }
  }
  price: 1100
}
```

- **Color-tint rims** omit `itemModel` and automatically tint every native vehicle's `wheel_*_tint` spoke/alloy mesh.
- **Custom 3D rim models** set `skin.itemModel: "myvehicles:rims/my_wheel"` to replace the wheel mesh completely.
- Run `/vadmin reload` to pick up new rims immediately.

## 3. Adding Optional ModelEngine (`.bbmodel`) Vehicles

If ModelEngine R4 is installed and `rendering.modelengine-enabled: true` is set in `config.yml`:

1. Place your `.bbmodel` blueprint in `plugins/ModelEngine/blueprints/`.
2. Copy `plugins/CityVehicles/vehicles/example-modelengine-car.hjson.example` to `plugins/CityVehicles/vehicles/<your_id>.hjson`.
3. Configure `modelId`, animations, and optional bone overrides (auto-detection discovers wheels, steering wheel, seats, headlights, and brakelights automatically).
4. Run `/vadmin reload`.

## 4. Rebuilding the Bundled Default Resource Pack

Source-of-truth Blockbench exports live in `assets_bbmodel/` (39 vehicles). Rebuild `src/main/resources/pack/CityVehicles-Pack.zip` and `src/main/resources/vehiclesplus/manifest.json` with:

```bash
./gradlew buildResourcePack
```

(Or directly: `python3 scripts/build_default_pack.py`, requiring Python 3 and Pillow.)
