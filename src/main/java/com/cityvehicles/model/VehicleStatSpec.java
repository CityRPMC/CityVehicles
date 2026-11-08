package com.cityvehicles.model;

import java.util.EnumMap;
import java.util.Map;

/**
 * Mechanical & physics specification for a vehicle template, supporting VehiclesPlus stat upgrades,
 * MTVehicles fuel/water settings, and MWOF 5-speed gearbox + handbrake drift physics.
 */
public record VehicleStatSpec(
        double baseMaxSpeedKmh,
        double maxSpeedUpgradeBonusKmh,
        double maxSpeedUpgradeStepKmh,
        double maxSpeedUpgradeCost,

        double baseFuelTankLiters,
        double maxFuelTankBonusLiters,
        double fuelTankUpgradeStepLiters,
        double fuelTankUpgradeCost,
        double fuelConsumptionRate,
        String fuelTypeId,

        double baseAcceleration,
        double maxAccelerationBonus,
        double accelerationUpgradeStep,
        double accelerationUpgradeCost,

        double baseTurningRadius,
        double maxTurningRadiusBonus,
        double turningUpgradeStep,
        double turningUpgradeCost,

        double brakeForce,
        double maxHealth,
        boolean handbrakeDriftEnabled,
        boolean realisticGearboxEnabled,
        boolean hornEnabled,
        String hornSound,

        double hitboxLength,
        double hitboxWidth,
        double hitboxHeight,
        Map<SurfaceType, Double> surfaceMultipliers
) {
    public VehicleStatSpec {
        if (fuelTypeId == null || fuelTypeId.isBlank()) {
            fuelTypeId = "GASOLINE";
        }
        if (hornSound == null || hornSound.isBlank()) {
            hornSound = "BLOCK_NOTE_BLOCK_BASS";
        }
        if (surfaceMultipliers == null || surfaceMultipliers.isEmpty()) {
            Map<SurfaceType, Double> defaults = new EnumMap<>(SurfaceType.class);
            for (SurfaceType st : SurfaceType.values()) {
                defaults.put(st, st.getDefaultSpeedMultiplier());
            }
            surfaceMultipliers = Map.copyOf(defaults);
        } else {
            surfaceMultipliers = Map.copyOf(surfaceMultipliers);
        }
        if (hitboxLength <= 0.1) hitboxLength = 3.2;
        if (hitboxWidth <= 0.1) hitboxWidth = 1.8;
        if (hitboxHeight <= 0.1) hitboxHeight = 1.6;
        if (maxHealth <= 1.0) maxHealth = 200.0;
    }

    public static VehicleStatSpec defaultForCategory(VehicleCategory category) {
        return switch (category) {
            case BIKE -> new VehicleStatSpec(
                    115.0, 40.0, 5.0, 1000.0,
                    35.0, 25.0, 5.0, 500.0, 0.35, "GASOLINE",
                    14.0, 8.0, 1.0, 800.0,
                    12.0, 5.0, 1.0, 600.0,
                    16.0, 120.0, true, true, true, "BLOCK_NOTE_BLOCK_FLUTE",
                    2.1, 0.9, 1.4, Map.of()
            );
            case BOAT -> new VehicleStatSpec(
                    95.0, 35.0, 5.0, 1200.0,
                    80.0, 40.0, 10.0, 750.0, 0.55, "GASOLINE",
                    10.0, 6.0, 1.0, 900.0,
                    8.0, 4.0, 1.0, 700.0,
                    8.0, 220.0, false, false, true, "EVENT_RAID_HORN",
                    4.0, 2.0, 1.5, Map.of(SurfaceType.WATER, 1.0, SurfaceType.SOLID, 0.05)
            );
            case PLANE -> new VehicleStatSpec(
                    160.0, 60.0, 10.0, 2500.0,
                    150.0, 100.0, 20.0, 1500.0, 0.85, "AVIATION_JET",
                    12.0, 8.0, 1.0, 1500.0,
                    7.0, 4.0, 1.0, 1200.0,
                    12.0, 300.0, false, false, false, "BLOCK_NOTE_BLOCK_CHIME",
                    5.5, 5.0, 2.2, Map.of(SurfaceType.AIR, 1.0, SurfaceType.SOLID, 0.85)
            );
            case HELICOPTER -> new VehicleStatSpec(
                    135.0, 45.0, 5.0, 2500.0,
                    140.0, 80.0, 20.0, 1500.0, 0.90, "AVIATION_JET",
                    11.0, 6.0, 1.0, 1500.0,
                    10.0, 5.0, 1.0, 1200.0,
                    14.0, 280.0, false, false, false, "BLOCK_NOTE_BLOCK_BELL",
                    5.0, 2.2, 2.4, Map.of(SurfaceType.AIR, 1.0, SurfaceType.SOLID, 0.5)
            );
            case TANK -> new VehicleStatSpec(
                    65.0, 20.0, 5.0, 3000.0,
                    200.0, 100.0, 25.0, 2000.0, 1.25, "DIESEL",
                    8.0, 4.0, 1.0, 1800.0,
                    10.0, 4.0, 1.0, 1200.0,
                    22.0, 600.0, false, true, true, "EVENT_RAID_HORN",
                    4.6, 2.8, 2.4, Map.of(SurfaceType.SOLID, 1.0, SurfaceType.DUSTY, 1.0, SurfaceType.SNOWY, 0.95)
            );
            case SUBMARINE -> new VehicleStatSpec(
                    75.0, 25.0, 5.0, 2000.0,
                    160.0, 80.0, 20.0, 1400.0, 0.65, "DIESEL",
                    9.0, 4.0, 1.0, 1100.0,
                    8.0, 4.0, 1.0, 900.0,
                    12.0, 350.0, false, false, true, "BLOCK_CONDUIT_AMBIENT",
                    4.2, 1.8, 2.0, Map.of(SurfaceType.WATER, 1.0)
            );
            case HOVERCRAFT -> new VehicleStatSpec(
                    105.0, 35.0, 5.0, 1600.0,
                    90.0, 50.0, 10.0, 900.0, 0.65, "GASOLINE",
                    12.0, 6.0, 1.0, 1000.0,
                    11.0, 5.0, 1.0, 800.0,
                    10.0, 200.0, true, false, true, "BLOCK_NOTE_BLOCK_BASS",
                    3.6, 2.2, 1.6, Map.of(SurfaceType.SOLID, 1.0, SurfaceType.WATER, 1.0, SurfaceType.SLIPPERY, 1.0, SurfaceType.SNOWY, 1.0, SurfaceType.DUSTY, 1.0)
            );
            case DRILL -> new VehicleStatSpec(
                    50.0, 20.0, 5.0, 2200.0,
                    180.0, 90.0, 15.0, 1200.0, 1.10, "DIESEL",
                    8.0, 4.0, 1.0, 1200.0,
                    7.0, 3.0, 1.0, 1000.0,
                    20.0, 500.0, false, true, true, "BLOCK_ANVIL_LAND",
                    4.0, 2.2, 2.2, Map.of()
            );
            case FORKLIFT -> new VehicleStatSpec(
                    55.0, 20.0, 5.0, 1000.0,
                    70.0, 40.0, 10.0, 600.0, 0.45, "DIESEL",
                    10.0, 5.0, 1.0, 700.0,
                    14.0, 5.0, 1.0, 600.0,
                    18.0, 240.0, false, true, true, "BLOCK_NOTE_BLOCK_BIT",
                    2.8, 1.6, 2.3, Map.of()
            );
            case CAR -> new VehicleStatSpec(
                    110.0, 45.0, 5.0, 1250.0,
                    65.0, 45.0, 10.0, 650.0, 0.45, "GASOLINE",
                    12.0, 6.0, 1.0, 950.0,
                    9.5, 4.5, 1.0, 750.0,
                    15.0, 200.0, true, true, true, "BLOCK_NOTE_BLOCK_BASS",
                    3.6, 1.9, 1.6, Map.of()
            );
        };
    }
}
