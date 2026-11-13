package com.cityvehicles.model;

import java.util.EnumMap;
import java.util.Map;

/**
 * Mechanical & physics specification for a vehicle template, matching VehiclesPlus stat upgrades,
 * fuel consumption, flight liftoff speeds, and surface multipliers.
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
        double liftoffSpeedKmh,
        boolean handbrakeDriftEnabled,
        boolean realisticGearboxEnabled,
        boolean realisticSteering,
        boolean exitWhileMoving,

        double hitboxLength,
        double hitboxWidth,
        double hitboxHeight,
        Map<SurfaceType, Double> surfaceMultipliers
) {
    public VehicleStatSpec {
        if (fuelTypeId == null || fuelTypeId.isBlank()) {
            fuelTypeId = "GASOLINE";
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
        if (maxHealth <= 1.0) maxHealth = 100.0;
        if (liftoffSpeedKmh <= 0.0) liftoffSpeedKmh = 45.0;
    }

    public static VehicleStatSpec defaultForCategory(VehicleCategory category) {
        return switch (category) {
            case BIKE -> new VehicleStatSpec(
                    85.0, 35.0, 5.0, 1000.0,
                    30.0, 20.0, 5.0, 500.0, 2.5, "GASOLINE",
                    60.0, 25.0, 5.0, 800.0,
                    11.0, 5.0, 1.0, 600.0,
                    16.0, 100.0, 45.0, true, true, true, true,
                    2.1, 0.9, 1.4, Map.of()
            );
            case BOAT -> new VehicleStatSpec(
                    95.0, 35.0, 5.0, 1200.0,
                    80.0, 40.0, 10.0, 750.0, 3.5, "GASOLINE",
                    50.0, 25.0, 5.0, 900.0,
                    8.0, 4.0, 1.0, 700.0,
                    10.0, 150.0, 45.0, false, false, true, true,
                    4.0, 2.0, 1.5, Map.of(SurfaceType.WATER, 1.0, SurfaceType.SOLID, 0.05)
            );
            case PLANE -> new VehicleStatSpec(
                    160.0, 60.0, 10.0, 2500.0,
                    150.0, 100.0, 20.0, 1500.0, 5.0, "AVIATION_JET",
                    55.0, 30.0, 5.0, 1500.0,
                    7.0, 4.0, 1.0, 1200.0,
                    12.0, 250.0, 50.0, false, false, true, false,
                    5.5, 5.0, 2.2, Map.of(SurfaceType.AIR, 1.0, SurfaceType.SOLID, 0.85)
            );
            case HELICOPTER -> new VehicleStatSpec(
                    135.0, 45.0, 5.0, 2500.0,
                    140.0, 80.0, 20.0, 1500.0, 5.0, "AVIATION_JET",
                    50.0, 30.0, 5.0, 1500.0,
                    10.0, 5.0, 1.0, 1200.0,
                    14.0, 250.0, 30.0, false, false, false, false,
                    5.0, 2.2, 2.4, Map.of(SurfaceType.AIR, 1.0, SurfaceType.SOLID, 0.5)
            );
            case TANK -> new VehicleStatSpec(
                    65.0, 20.0, 5.0, 3000.0,
                    200.0, 100.0, 25.0, 2000.0, 6.0, "DIESEL",
                    45.0, 20.0, 5.0, 1800.0,
                    10.0, 4.0, 1.0, 1200.0,
                    22.0, 500.0, 45.0, false, true, false, true,
                    4.6, 2.8, 2.4, Map.of(SurfaceType.SOLID, 1.0, SurfaceType.DUSTY, 1.0, SurfaceType.SNOWY, 0.95)
            );
            case SUBMARINE -> new VehicleStatSpec(
                    75.0, 25.0, 5.0, 2000.0,
                    160.0, 80.0, 20.0, 1400.0, 4.0, "DIESEL",
                    45.0, 20.0, 5.0, 1100.0,
                    8.0, 4.0, 1.0, 900.0,
                    12.0, 300.0, 45.0, false, false, true, true,
                    4.2, 1.8, 2.0, Map.of(SurfaceType.WATER, 1.0)
            );
            case HOVERCRAFT -> new VehicleStatSpec(
                    105.0, 35.0, 5.0, 1600.0,
                    90.0, 50.0, 10.0, 900.0, 4.0, "GASOLINE",
                    55.0, 25.0, 5.0, 1000.0,
                    11.0, 5.0, 1.0, 800.0,
                    10.0, 200.0, 45.0, true, false, true, true,
                    3.6, 2.2, 1.6, Map.of(SurfaceType.SOLID, 1.0, SurfaceType.WATER, 1.0, SurfaceType.SLIPPERY, 1.0, SurfaceType.SNOWY, 1.0, SurfaceType.DUSTY, 1.0)
            );
            case DRILL -> new VehicleStatSpec(
                    50.0, 20.0, 5.0, 2200.0,
                    180.0, 90.0, 15.0, 1200.0, 5.5, "DIESEL",
                    45.0, 20.0, 5.0, 1200.0,
                    7.0, 3.0, 1.0, 1000.0,
                    20.0, 400.0, 45.0, false, true, true, true,
                    4.0, 2.2, 2.2, Map.of()
            );
            case FORKLIFT -> new VehicleStatSpec(
                    55.0, 20.0, 5.0, 1000.0,
                    70.0, 40.0, 10.0, 600.0, 3.0, "DIESEL",
                    50.0, 20.0, 5.0, 700.0,
                    14.0, 5.0, 1.0, 600.0,
                    18.0, 200.0, 45.0, false, true, true, true,
                    2.8, 1.6, 2.3, Map.of()
            );
            case CAR -> new VehicleStatSpec(
                    100.0, 40.0, 5.0, 1500.0,
                    50.0, 30.0, 5.0, 1000.0, 4.0, "GASOLINE",
                    60.0, 30.0, 5.0, 1250.0,
                    9.0, 6.0, 1.0, 1000.0,
                    15.0, 100.0, 45.0, true, true, true, true,
                    3.6, 1.9, 1.6, Map.of()
            );
        };
    }
}
