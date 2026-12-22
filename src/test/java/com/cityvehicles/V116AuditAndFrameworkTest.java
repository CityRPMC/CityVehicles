package com.cityvehicles;

import com.cityvehicles.agreement.AgreementManager;
import com.cityvehicles.audit.AuditLog;
import com.cityvehicles.enforcement.TicketManager;
import com.cityvehicles.gui.GuiManager;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.physics.PhysicsEngine;
import com.cityvehicles.storage.DatabaseManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class V116AuditAndFrameworkTest {

    @Test
    void testFingerprintDetectsBaitAndSwitchAndRekeyResetsOnTransfer() {
        UUID owner = UUID.randomUUID();
        UUID friend = UUID.randomUUID();
        UUID buyer = UUID.randomUUID();

        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), "cv_supercar", owner);
        ov.setLicensePlate("APEX-16");
        ov.setCurrentHealth(200.0);
        ov.addSharedDriver(friend);

        String fp1 = AgreementManager.computeFingerprint(ov);
        ov.setCurrentHealth(150.0); // lessor damages car before lessee accepts
        String fp2 = AgreementManager.computeFingerprint(ov);
        assertNotEquals(fp1, fp2, "Fingerprint must change when vehicle condition changes");

        int oldGen = ov.getKeyGeneration();
        ov.resetForNewOwner(buyer);
        assertEquals(buyer, ov.getOwnerUuid());
        assertFalse(ov.isSharedDriver(friend), "Old shared drivers must be cleared on ownership transfer");
        assertTrue(ov.getKeyGeneration() > oldGen, "Key generation must bump to invalidate old keys");
    }

    @Test
    void testEscrowSettlementAndConditionSellRefund() {
        // Damage deduction capped at escrow held
        double[] s1 = AgreementManager.computeEscrowSettlement(500.0, 200.0, 160.0, 5.0, false);
        assertEquals(200.0, s1[0], 0.01);
        assertEquals(300.0, s1[1], 0.01);

        double[] s2 = AgreementManager.computeEscrowSettlement(100.0, 200.0, 50.0, 5.0, false);
        assertEquals(100.0, s2[0], 0.01);
        assertEquals(0.0, s2[1], 0.01);

        double[] forfeit = AgreementManager.computeEscrowSettlement(400.0, 200.0, 200.0, 5.0, true);
        assertEquals(400.0, forfeit[0], 0.01);
        assertEquals(0.0, forfeit[1], 0.01);

        // Condition-based sell-back: full health vs wrecked
        double mint = GuiManager.computeConditionSellRefund(10_000.0, 0.60, 200.0, 200.0, 500.0);
        double wrecked = GuiManager.computeConditionSellRefund(10_000.0, 0.60, 0.0, 200.0, 500.0);
        assertEquals(6_200.0, mint, 0.01);
        assertEquals(2_600.0, wrecked, 0.01);
        assertTrue(mint > wrecked);
    }

    @Test
    void testImpoundDailyStorageFeeAndCarVsCarCollisionMath() {
        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), "cv_sedan", UUID.randomUUID());
        long start = 1_000_000_000L;
        ov.setImpoundedAtMs(start);
        assertEquals(500.0, VehicleManager.computeImpoundReleaseFee(ov, 500.0, 100.0, start + 3_600_000L), 0.01);
        assertEquals(800.0, VehicleManager.computeImpoundReleaseFee(ov, 500.0, 100.0, start + 3 * 86_400_000L), 0.01);

        assertTrue(PhysicsEngine.checkBoundingCircleCollision(0, 0, 2.0, 3.0, 0, 1.5));
        assertFalse(PhysicsEngine.checkBoundingCircleCollision(0, 0, 2.0, 5.0, 0, 1.5));
    }

    @Test
    void testTicketLedgerAndAuditLogPersistence(@TempDir Path tmpDir) throws Exception {
        DatabaseManager db = new DatabaseManager(tmpDir.resolve("test_v116.db"), Logger.getAnonymousLogger());
        db.initializeSchema();
        AuditLog audit = new AuditLog(db);
        TicketManager tickets = new TicketManager(db, Logger.getAnonymousLogger());
        tickets.setAuditLog(audit);

        UUID owner = UUID.randomUUID();
        OwnedVehicle ov = new OwnedVehicle(UUID.randomUUID(), "cv_muscle", owner);
        ov.setLicensePlate("FAST-99");

        var t1 = tickets.issue(ov, "SpeedCam:main", 350.0, "Speeding 120/60 km/h", false);
        assertTrue(t1.id() > 0);
        assertEquals(1, tickets.outstandingCount(owner));
        assertEquals(350.0, tickets.outstandingTotal(owner), 0.01);
        assertTrue(tickets.markPaid(t1.id()));
        assertEquals(0, tickets.outstandingCount(owner));

        // Flush async writes & verify audit row query
        db.shutdownAndFlush(java.util.List.of(), java.util.List.of());
        var rows = audit.query("FAST-99", 10);
        assertFalse(rows.isEmpty());
        assertEquals("TICKET_ISSUED", rows.getFirst().action());
    }
}
