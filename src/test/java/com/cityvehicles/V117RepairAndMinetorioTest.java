package com.cityvehicles;

import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.repair.RepairManager;
import com.cityvehicles.storage.DatabaseManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class V117RepairAndMinetorioTest {

    @Test
    void testComponentCrashDamageAndOverallHealthSync() {
        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", UUID.randomUUID());
        ov.setCurrentHealth(200.0);

        ov.applyComponentCrashDamage(100.0, 200.0); // 50% hit
        assertEquals(70.0, ov.getBodyHealth(), 0.01);
        assertEquals(77.5, ov.getEngineHealth(), 0.01);
        assertEquals(87.5, ov.getTireHealth(), 0.01);
        assertEquals(95.0, ov.getBatteryHealth(), 0.01);
        assertFalse(ov.isBroken());
        assertTrue(ov.getCurrentHealth() < 200.0 && ov.getCurrentHealth() > 100.0);

        // Wreck body -> vehicle becomes broken
        ov.applyComponentCrashDamage(300.0, 200.0);
        assertEquals(0.0, ov.getBodyHealth(), 0.01);
        assertTrue(ov.isBroken());
    }

    @Test
    void testRepairManagerRestoresSubsystemsWithMechanicBonus() {
        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), "cv_pickup", UUID.randomUUID());
        ov.setEngineHealth(20.0);
        ov.setBodyHealth(30.0);
        ov.setTireHealth(0.0);
        ov.setBatteryHealth(10.0);
        ov.syncOverallHealth(200.0);

        // Mechanic +25% bonus on 50% engine repair = +62.5%
        RepairManager.applyRepairAmount(ov, 200.0, RepairManager.RepairTarget.ENGINE, 50.0, 1.25);
        assertEquals(82.5, ov.getEngineHealth(), 0.01);

        // Minetorio Spare Parts restores both engine & body
        RepairManager.applyRepairAmount(ov, 200.0, RepairManager.RepairTarget.MINETORIO_SPARE, 35.0, 1.0);
        assertEquals(100.0, ov.getEngineHealth(), 0.01);
        assertEquals(54.5, ov.getBodyHealth(), 0.01);

        // Full tire & battery restore
        RepairManager.applyRepairAmount(ov, 200.0, RepairManager.RepairTarget.TIRES, 100.0, 1.0);
        RepairManager.applyRepairAmount(ov, 200.0, RepairManager.RepairTarget.BATTERY, 100.0, 1.0);
        assertEquals(100.0, ov.getTireHealth(), 0.01);
        assertEquals(100.0, ov.getBatteryHealth(), 0.01);

        // Full overhaul resets everything
        RepairManager.applyRepairAmount(ov, 200.0, RepairManager.RepairTarget.ALL, 100.0, 1.0);
        assertEquals(200.0, ov.getCurrentHealth(), 0.01);
        assertEquals(100.0, ov.getBodyHealth(), 0.01);
        assertFalse(ov.isBroken());
    }

    @Test
    void testDatabaseRoundTripForComponentHealth(@TempDir Path tmpDir) throws Exception {
        DatabaseManager db = new DatabaseManager(tmpDir.resolve("test_v117.db"), Logger.getAnonymousLogger());
        db.initializeSchema();

        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), "cv_lamborghini", UUID.randomUUID());
        ov.setEngineHealth(42.5);
        ov.setBodyHealth(61.0);
        ov.setTireHealth(18.25);
        ov.setBatteryHealth(88.0);
        ov.syncOverallHealth(200.0);

        db.saveVehicle(ov);
        List<OwnedVehicle> loaded = db.loadAllVehicles();
        assertEquals(1, loaded.size());

        OwnedVehicle back = loaded.getFirst();
        assertEquals(42.5, back.getEngineHealth(), 0.01);
        assertEquals(61.0, back.getBodyHealth(), 0.01);
        assertEquals(18.25, back.getTireHealth(), 0.01);
        assertEquals(88.0, back.getBatteryHealth(), 0.01);
    }
}
