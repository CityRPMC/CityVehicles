# Custom Vehicles and Wheel Rims

You can add your own vehicles and wheel rims through config files without editing the plugin JAR.

## 1. Adding an `ItemDisplay` Vehicle

1. Add the vehicle models to your server resource pack (Nexo, ItemsAdder, or vanilla):
   - Provide a `body` model. To support `/v paint` and animated wraps, add a `body_tint` model with `tintindex: 0` on paintable faces and a `minecraft:dye` tint in its item definition.
   - Provide `wheel_fl`, `wheel_fr`, `wheel_rl`, and `wheel_rr` models centered on `[8, 8, 8]` so steering and rolling pivot around the axle.
   - Optional: add `wheel_*_tint` models with `tintindex: 0` on spoke/alloy faces only (`rim_*`) so rim swaps do not tint the rubber tire.
2. Copy `plugins/CityVehicles/vehicles/example-native-car.hjson.example` to `plugins/CityVehicles/vehicles/<your_id>.hjson`.
3. Update `id`, `displayName`, `typeId`, `hitbox`, `parts` (seats), and `rig.parts` item model keys and offsets in meters (`x` = left/right, `y` = up, `z` = forward).
4. Run `/vadmin reload`.

## 2. Adding Wheel Rims

Create a file at `plugins/CityVehicles/rims/<rim_id>.hjson`:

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

- **Tint-only rims:** omit `itemModel` to dye each vehicle's `wheel_*_tint` mesh.
- **Custom 3D rim models:** set `skin.itemModel: "myvehicles:rims/my_wheel"` to swap the wheel mesh.
- Run `/vadmin reload` to load the new rim.

## 3. Adding ModelEngine R4 Vehicles

With ModelEngine R4 installed and `rendering.modelengine-enabled: true` in `config.yml`:

1. Put your `.bbmodel` file in `plugins/ModelEngine/blueprints/`.
2. Copy `plugins/CityVehicles/vehicles/example-modelengine-car.hjson.example` to `plugins/CityVehicles/vehicles/<your_id>.hjson`.
3. Set `modelId`, animations, and any bone overrides. Wheels, steering wheels, seats, headlights, and brake lights are detected by bone name by default.
4. Run `/vadmin reload`.

## 4. Rebuilding the Bundled Resource Pack

The 69 Blockbench source exports live in `assets_bbmodel/`. To rebuild `src/main/resources/pack/CityVehicles-Pack.zip` and `src/main/resources/vehiclesplus/manifest.json`:

```bash
./gradlew buildResourcePack
```

You can also run `python3 scripts/build_default_pack.py` directly (requires Python 3.10+ and Pillow).
