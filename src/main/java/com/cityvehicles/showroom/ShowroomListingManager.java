package com.cityvehicles.showroom;

import com.cityvehicles.api.event.VehicleDespawnEvent;
import com.cityvehicles.audit.AuditLog;
import com.cityvehicles.economy.EconomyBridge;
import com.cityvehicles.economy.Payments;
import com.cityvehicles.integration.CityCorpBridge;
import com.cityvehicles.integration.CityRealtyBridge;
import com.cityvehicles.integration.CityTaxesBridge;
import com.cityvehicles.item.VehicleItemManager;
import com.cityvehicles.manager.VehicleManager;
import com.cityvehicles.message.MessageService;
import com.cityvehicles.model.ActiveVehicle;
import com.cityvehicles.model.OwnedVehicle;
import com.cityvehicles.model.VehicleTemplate;
import com.cityvehicles.permission.CityPermissions;
import com.cityvehicles.repair.RepairManager;
import com.cityvehicles.transfer.TransferManager;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * Park-to-Sell Showroom Display Listings ({@code /v forsale <price> [corp:<name>]}) with:
 * <ul>
 *   <li>Floating CityCorp-style clickable signboard ({@link TextDisplay} + {@link Interaction}) above the vehicle.</li>
 *   <li>Per-{@code CityRealty}-plot showroom cap (default {@code 5}, configurable in {@code config.yml}).</li>
 *   <li>2-click inspect &amp; buy flow (works even when the seller is offline) with atomic Vault payouts.</li>
 *   <li>Admin lag-mitigation toggle ({@code /vadmin showroom hide|show|toggle}).</li>
 * </ul>
 */
public class ShowroomListingManager {

    private static final MiniMessage MM = MiniMessage.miniMessage();
    private static final long CONFIRM_TTL_MS = 15_000L;

    public record ShowroomListing(
            UUID vehicleUuid,
            UUID sellerUuid,
            String corpName,
            double price,
            String worldName,
            double x,
            double y,
            double z,
            float yaw,
            String plotId,
            long listedAtMs
    ) {}

    private record ConfirmPurchase(UUID vehicleUuid, double price, long expiresAtMs) {}

    private final Path file;
    private final Logger logger;
    private final VehicleManager vehicleManager;
    private final VehicleItemManager itemManager;
    private final EconomyBridge economy;
    private final CityCorpBridge corpBridge;
    private final CityRealtyBridge realtyBridge;
    private final TransferManager transferManager;
    private final AuditLog auditLog;
    private CityTaxesBridge taxesBridge;
    private MessageService messageService;

    private volatile boolean hidden = false;
    private volatile boolean autoHiddenForLag = false;
    private final Map<UUID, ShowroomListing> listingsByVehicle = new ConcurrentHashMap<>();
    private final Map<String, java.util.Set<UUID>> listingsByChunk = new ConcurrentHashMap<>();
    private final Map<UUID, String> chunkKeyByVehicle = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> signDisplayByVehicle = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> signInteractionByVehicle = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> interactionToVehicle = new ConcurrentHashMap<>();
    private final Map<UUID, ConfirmPurchase> pendingConfirmByBuyer = new ConcurrentHashMap<>();

    public ShowroomListingManager(
            Path dataFolder,
            Logger logger,
            VehicleManager vehicleManager,
            VehicleItemManager itemManager,
            EconomyBridge economy,
            CityCorpBridge corpBridge,
            CityRealtyBridge realtyBridge,
            TransferManager transferManager,
            AuditLog auditLog
    ) {
        this.file = dataFolder.resolve("showroom_listings.yml");
        this.logger = logger;
        this.vehicleManager = vehicleManager;
        this.itemManager = itemManager;
        this.economy = economy;
        this.corpBridge = corpBridge;
        this.realtyBridge = realtyBridge;
        this.transferManager = transferManager;
        this.auditLog = auditLog;
    }

    public void setMessageService(MessageService messageService) {
        this.messageService = messageService;
    }

    public void setTaxesBridge(CityTaxesBridge taxesBridge) {
        this.taxesBridge = taxesBridge;
    }

    public boolean isHidden() {
        return hidden || autoHiddenForLag;
    }

    public boolean isManuallyHidden() {
        return hidden;
    }

    public boolean isAutoHiddenForLag() {
        return autoHiddenForLag;
    }

    public int getSpawnedSignEntityCount() {
        return signDisplayByVehicle.size() + signInteractionByVehicle.size();
    }

    private static String chunkKey(String worldName, int cx, int cz) {
        return worldName + ":" + cx + ":" + cz;
    }

    private void indexListingChunk(ShowroomListing l) {
        if (l == null) return;
        UUID vid = l.vehicleUuid();
        String newKey = chunkKey(l.worldName(), Location.locToBlock(l.x()) >> 4, Location.locToBlock(l.z()) >> 4);
        String oldKey = chunkKeyByVehicle.put(vid, newKey);
        if (oldKey != null && !oldKey.equals(newKey)) {
            unindexChunkEntry(oldKey, vid);
        }
        listingsByChunk.computeIfAbsent(newKey, k -> ConcurrentHashMap.newKeySet()).add(vid);
    }

    private void removeListingChunkIndex(UUID vid) {
        if (vid == null) return;
        String oldKey = chunkKeyByVehicle.remove(vid);
        if (oldKey != null) {
            unindexChunkEntry(oldKey, vid);
        }
    }

    private void unindexChunkEntry(String key, UUID vid) {
        java.util.Set<UUID> set = listingsByChunk.get(key);
        if (set != null) {
            set.remove(vid);
            if (set.isEmpty()) {
                listingsByChunk.remove(key, set);
            }
        }
    }

    public boolean isListed(UUID vehicleUuid) {
        return vehicleUuid != null && listingsByVehicle.containsKey(vehicleUuid);
    }

    public Optional<ShowroomListing> getListing(UUID vehicleUuid) {
        return vehicleUuid == null ? Optional.empty() : Optional.ofNullable(listingsByVehicle.get(vehicleUuid));
    }

    public Collection<ShowroomListing> getAllListings() {
        return Collections.unmodifiableCollection(listingsByVehicle.values());
    }

    public Optional<UUID> getVehicleForSignEntity(UUID entityUuid) {
        return entityUuid == null ? Optional.empty() : Optional.ofNullable(interactionToVehicle.get(entityUuid));
    }

    public int countListingsInPlot(String plotId) {
        if (plotId == null || plotId.isBlank()) return 0;
        int count = 0;
        for (ShowroomListing l : listingsByVehicle.values()) {
            if (plotId.equalsIgnoreCase(l.plotId())) count++;
        }
        return count;
    }

    public int countListingsBySeller(UUID sellerUuid) {
        if (sellerUuid == null) return 0;
        int count = 0;
        for (ShowroomListing l : listingsByVehicle.values()) {
            if (sellerUuid.equals(l.sellerUuid())) count++;
        }
        return count;
    }

    public boolean canPlaceListing(Location loc, UUID sellerUuid, FileConfiguration cfg) {
        int maxPerPlot = cfg != null ? Math.max(1, cfg.getInt("showroom.max-per-plot", 5)) : 5;
        int maxOutside = cfg != null ? Math.max(1, cfg.getInt("showroom.max-per-player-outside-plot", 5)) : 5;
        String plotId = (realtyBridge != null && realtyBridge.isAvailable())
                ? realtyBridge.getPlotIdAt(loc).orElse(null) : null;
        if (plotId != null) {
            return countListingsInPlot(plotId) < maxPerPlot;
        }
        return countListingsBySeller(sellerUuid) < maxOutside;
    }

    public void load() {
        listingsByVehicle.clear();
        listingsByChunk.clear();
        chunkKeyByVehicle.clear();
        if (!Files.isRegularFile(file)) return;
        try {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file.toFile());
            this.hidden = yaml.getBoolean("hidden", false);
            ConfigurationSection root = yaml.getConfigurationSection("listings");
            if (root == null) return;
            for (String key : root.getKeys(false)) {
                ConfigurationSection s = root.getConfigurationSection(key);
                if (s == null) continue;
                try {
                    UUID vid = UUID.fromString(key);
                    UUID seller = UUID.fromString(s.getString("seller", ""));
                    String corp = s.getString("corp", null);
                    if (corp != null && corp.isBlank()) corp = null;
                    String plotId = s.getString("plot-id", null);
                    if (plotId != null && plotId.isBlank()) plotId = null;
                    ShowroomListing loaded = new ShowroomListing(
                            vid, seller, corp,
                            Math.max(0.0, s.getDouble("price", 0.0)),
                            s.getString("world", "world"),
                            s.getDouble("x"), s.getDouble("y"), s.getDouble("z"),
                            (float) s.getDouble("yaw", 0.0),
                            plotId,
                            s.getLong("listed-at-ms", System.currentTimeMillis())
                    );
                    listingsByVehicle.put(vid, loaded);
                    indexListingChunk(loaded);
                } catch (Exception ignored) {
                }
            }
            if (logger != null && !listingsByVehicle.isEmpty()) {
                logger.info("Loaded " + listingsByVehicle.size() + " showroom display listing(s) (hidden=" + hidden + ").");
            }
        } catch (Exception e) {
            if (logger != null) logger.warning("Failed to load showroom_listings.yml: " + e.getMessage());
        }
    }

    public void save() {
        try {
            Files.createDirectories(file.getParent());
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.set("hidden", hidden);
            for (ShowroomListing l : listingsByVehicle.values()) {
                String base = "listings." + l.vehicleUuid();
                yaml.set(base + ".seller", l.sellerUuid().toString());
                if (l.corpName() != null && !l.corpName().isBlank()) yaml.set(base + ".corp", l.corpName());
                yaml.set(base + ".price", l.price());
                yaml.set(base + ".world", l.worldName());
                yaml.set(base + ".x", l.x());
                yaml.set(base + ".y", l.y());
                yaml.set(base + ".z", l.z());
                yaml.set(base + ".yaw", l.yaw());
                if (l.plotId() != null && !l.plotId().isBlank()) yaml.set(base + ".plot-id", l.plotId());
                yaml.set(base + ".listed-at-ms", l.listedAtMs());
            }
            yaml.save(file.toFile());
        } catch (Exception e) {
            if (logger != null) logger.warning("Failed to save showroom_listings.yml: " + e.getMessage());
        }
    }

    public boolean listForSale(Player seller, ActiveVehicle vehicle, double price, String corpName, FileConfiguration cfg) {
        if (seller == null || vehicle == null) return false;
        if (price < 0.0 || !Double.isFinite(price)) {
            seller.sendMessage(MM.deserialize("<red>Price must be 0 or greater."));
            return false;
        }
        OwnedVehicle ov = vehicle.getOwnedVehicle();
        if (!seller.getUniqueId().equals(ov.getOwnerUuid()) && !CityPermissions.isAdmin(seller)) {
            seller.sendMessage(MM.deserialize("<red>Only the vehicle owner can list it for sale."));
            return false;
        }
        if (transferManager != null && transferManager.isTitleLocked(ov)) {
            seller.sendMessage(MM.deserialize("<red>" + MessageService.escape(transferManager.describeLock(ov))));
            return false;
        }
        if (ov.isImpounded()) {
            seller.sendMessage(MM.deserialize("<red>Cannot list an impounded vehicle for sale."));
            return false;
        }
        if (isListed(ov.getVehicleUuid())) {
            seller.sendMessage(MM.deserialize("<yellow>This vehicle is already listed for sale! Use <white>/v forsale cancel</white> first."));
            return false;
        }
        Location loc = vehicle.getLocation();
        if (!CityPermissions.isAdmin(seller) && !canPlaceListing(loc, seller.getUniqueId(), cfg)) {
            int maxPlot = cfg != null ? Math.max(1, cfg.getInt("showroom.max-per-plot", 5)) : 5;
            MessageService.sendOrFallback(messageService, seller, "showroom-cap-reached",
                    Map.of("max", maxPlot),
                    "<red>Showroom cap reached! Maximum <gold>%max%</gold> display vehicles per CityRealty plot.");
            return false;
        }

        String plotId = (realtyBridge != null && realtyBridge.isAvailable())
                ? realtyBridge.getPlotIdAt(loc).orElse(null) : null;
        String cleanCorp = (corpName == null || corpName.isBlank() || "none".equalsIgnoreCase(corpName))
                ? null : (corpName.toLowerCase(Locale.ROOT).startsWith("corp:") ? corpName.substring(5).trim() : corpName.trim());

        double roundedPrice = Math.round(price * 100.0) / 100.0;
        ov.setLocked(true);
        ov.setPersistentSpawn(true);
        ov.rememberParkedAt(loc);
        vehicleManager.saveOwnedVehicle(ov);

        vehicle.setShowroomDisplay(true);
        vehicle.setShowroomPrice(roundedPrice);
        vehicle.setCurrentSpeedKmh(0.0);

        ShowroomListing listing = new ShowroomListing(
                ov.getVehicleUuid(), ov.getOwnerUuid(), cleanCorp, roundedPrice,
                loc.getWorld() != null ? loc.getWorld().getName() : "world",
                loc.getX(), loc.getY(), loc.getZ(), loc.getYaw(),
                plotId, System.currentTimeMillis()
        );
        listingsByVehicle.put(ov.getVehicleUuid(), listing);
        indexListingChunk(listing);
        if (transferManager != null) {
            transferManager.cancelPendingOffersForVehicle(ov.getVehicleUuid());
        }
        save();
        if (!isHidden()) {
            spawnSignboard(listing, vehicle);
        }
        seller.playSound(loc, Sound.BLOCK_NOTE_BLOCK_CHIME, 0.9f, 1.3f);
        MessageService.sendOrFallback(messageService, seller, "showroom-listed",
                Map.of("plate", ov.getLicensePlate() != null ? ov.getLicensePlate() : ov.getTemplateId(),
                        "price", economy != null ? economy.format(roundedPrice) : String.format("$%.2f", roundedPrice)),
                "<green>🏷 Listed <white>%plate%</white> as a Showroom Display for <gold>%price%</gold>! <gray>(Click signboard to inspect/buy)");
        return true;
    }

    public boolean cancelListing(Player actor, UUID vehicleUuid) {
        ShowroomListing listing = listingsByVehicle.get(vehicleUuid);
        if (listing == null) return false;
        if (actor != null && !CityPermissions.isAdmin(actor) && !actor.getUniqueId().equals(listing.sellerUuid())) {
            actor.sendMessage(MM.deserialize("<red>Only the seller or an admin can cancel this showroom listing."));
            return false;
        }
        listingsByVehicle.remove(vehicleUuid);
        removeListingChunkIndex(vehicleUuid);
        removeSignboard(vehicleUuid);
        vehicleManager.getActiveVehicle(vehicleUuid).ifPresent(av -> {
            av.setShowroomDisplay(false);
            av.setShowroomPrice(0.0);
        });
        save();
        if (actor != null) {
            MessageService.sendOrFallback(messageService, actor, "showroom-cancelled",
                    Map.of(), "<yellow>Removed vehicle from showroom display.");
        }
        return true;
    }

    public void handleListingInteract(Player buyer, UUID vehicleUuid, FileConfiguration cfg) {
        ShowroomListing listing = listingsByVehicle.get(vehicleUuid);
        if (listing == null || buyer == null) return;
        OwnedVehicle ov = vehicleManager.getOwnedVehicle(vehicleUuid).orElse(null);
        if (ov == null) {
            cancelListing(null, vehicleUuid);
            return;
        }
        if (buyer.getUniqueId().equals(listing.sellerUuid()) || CityPermissions.isAdmin(buyer)) {
            if (buyer.isSneaking()) {
                cancelListing(buyer, vehicleUuid);
                return;
            }
        }
        VehicleTemplate tpl = vehicleManager.getTemplate(ov.getTemplateId()).orElse(null);
        String name = ov.getCustomName() != null ? ov.getCustomName() : (tpl != null ? tpl.displayName() : ov.getTemplateId());
        String priceStr = economy != null ? economy.format(listing.price()) : String.format("$%.2f", listing.price());
        String sellerLabel = listing.corpName() != null ? "corp:" + listing.corpName()
                : String.valueOf(Bukkit.getOfflinePlayer(listing.sellerUuid()).getName());

        long now = System.currentTimeMillis();
        ConfirmPurchase confirm = pendingConfirmByBuyer.get(buyer.getUniqueId());
        if (confirm == null || !vehicleUuid.equals(confirm.vehicleUuid())
                || Math.abs(confirm.price() - listing.price()) > 0.001 || now > confirm.expiresAtMs()) {
            pendingConfirmByBuyer.put(buyer.getUniqueId(), new ConfirmPurchase(vehicleUuid, listing.price(), now + CONFIRM_TTL_MS));
            buyer.sendMessage(MM.deserialize(
                    "<gold>═══ [FOR SALE] " + MessageService.escape(name) + " ═══</gold>\n"
                            + " <gray>• Plate: <yellow>" + MessageService.escape(ov.getLicensePlate()) + "</yellow> <dark_gray>| <gray>Seller: <white>" + MessageService.escape(sellerLabel) + "</white>\n"
                            + " <gray>• Condition: " + RepairManager.formatDiagnostics(ov) + "\n"
                            + String.format(" <gray>• Odometer: <aqua>%.1f km</aqua> <dark_gray>| <gray>Upgrades: <white>+%.0f spd / +%.1f acc</white>\n",
                                    ov.getOdometerKm(), ov.getSpeedBonus(), ov.getAccelerationBonus())
                            + " <green>Click again within 15s to BUY for <gold>" + priceStr + "</gold>!</green>"
            ));
            buyer.playSound(buyer.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 0.7f, 1.3f);
            return;
        }

        // Second click confirmed: execute purchase atomically!
        pendingConfirmByBuyer.remove(buyer.getUniqueId());
        if (buyer.getUniqueId().equals(listing.sellerUuid())) {
            buyer.sendMessage(MM.deserialize("<yellow>Shift+Click the vehicle or signboard to cancel your own listing."));
            return;
        }
        if (transferManager != null && transferManager.isTitleLocked(ov)) {
            buyer.sendMessage(MM.deserialize("<red>" + MessageService.escape(transferManager.describeLock(ov))));
            return;
        }
        int limit = CityPermissions.resolveGarageVehicleLimit(buyer, cfg != null ? cfg.getInt("limits.default-garage-vehicles", 10) : 10);
        long owned = vehicleManager.countOwnedVehicles(buyer.getUniqueId());
        if (owned >= limit) {
            buyer.sendMessage(MM.deserialize("<red>Your garage is full (<yellow>" + owned + "/" + limit + "</yellow>)."));
            return;
        }

        String taxNote = "";
        if (listing.price() > 0.0) {
            if (economy == null || !economy.isAvailable()) {
                buyer.sendMessage(MM.deserialize("<red>Economy service is unavailable right now."));
                return;
            }
            if (listing.corpName() != null && corpBridge != null) {
                CityCorpBridge.CorpTaxBreakdown tax = corpBridge.calculateChestShopTax(listing.corpName(), listing.price());
                if (!economy.withdraw(buyer, listing.price())) {
                    buyer.sendMessage(MM.deserialize("<red>Insufficient funds! Price: <gold>" + priceStr + "</gold>."));
                    return;
                }
                if (!corpBridge.depositToCorporation(listing.corpName(), buyer, tax.netSellerAmount(), "Showroom sale: " + ov.getLicensePlate())) {
                    economy.deposit(buyer, listing.price());
                    buyer.sendMessage(MM.deserialize("<red>Corporation deposit failed — your payment was refunded."));
                    return;
                }
                if (tax.taxAmount() > 0.0) {
                    boolean taxed = taxesBridge != null && taxesBridge.depositCorpTaxToTreasury(
                            buyer, tax.taxAmount(), "Showroom ChestShop tax: " + listing.corpName());
                    if (!taxed && logger != null) {
                        logger.warning("Showroom ChestShop tax deposit failed for corp " + listing.corpName()
                                + " (amount=" + tax.taxAmount() + ")");
                    }
                    taxNote = " <gray>(incl. <gold>" + economy.format(tax.taxAmount()) + "</gold> CityTaxes ChestShop tax)</gray>";
                }
                if (auditLog != null) {
                    auditLog.log(buyer, "SHOWROOM_CORP_SALE", ov, String.format("corp=%s gross=%.2f net=%.2f tax=%.2f",
                            listing.corpName(), tax.grossPrice(), tax.netSellerAmount(), tax.taxAmount()));
                }
            } else {
                OfflinePlayer sellerOffline = Bukkit.getOfflinePlayer(listing.sellerUuid());
                var res = Payments.transferPlayerToPlayer(
                        economy, buyer, sellerOffline, listing.price(),
                        auditLog, "SHOWROOM_SALE", ov,
                        String.format("seller=%s price=%.2f", listing.sellerUuid(), listing.price()),
                        logger);
                if (!res.success()) {
                    buyer.sendMessage(MM.deserialize("withdraw_failed".equals(res.failureReason())
                            ? "<red>Insufficient funds! Price: <gold>" + priceStr + "</gold>."
                            : "<red>Payment failed — refunded."));
                    return;
                }
            }
        }

        // Remove listing & signboard first, return trunk items safely to seller, then transfer title + issue key!
        listingsByVehicle.remove(vehicleUuid);
        removeListingChunkIndex(vehicleUuid);
        removeSignboard(vehicleUuid);
        save();
        if (transferManager != null) {
            transferManager.returnTrunkItemsSafe(ov, listing.sellerUuid(), "Showroom sale completed");
            transferManager.cancelPendingOffersForVehicle(vehicleUuid);
        }
        vehicleManager.forceDespawnVehicle(vehicleUuid, VehicleDespawnEvent.DespawnReason.RETURNED_TO_GARAGE, true);
        if (transferManager != null) {
            transferManager.transferTitleInternal(ov, buyer.getUniqueId());
        } else {
            ov.resetForNewOwner(buyer.getUniqueId());
            vehicleManager.saveOwnedVehicle(ov);
        }
        if (itemManager != null) {
            VehicleItemManager.giveItemOrDrop(buyer, itemManager.createUnifiedKey(tpl, ov));
        }

        buyer.playSound(buyer.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1.0f, 1.25f);
        buyer.sendMessage(MM.deserialize("<green>🎉 Purchased <gold>" + MessageService.escape(name) + "</gold> (<white>"
                + MessageService.escape(ov.getLicensePlate()) + "</white>) for <gold>" + priceStr + "</gold>!" + taxNote + " Smart Key issued."));
        Player sellerOnline = Bukkit.getPlayer(listing.sellerUuid());
        if (sellerOnline != null) {
            sellerOnline.sendMessage(MM.deserialize("<green>💰 <white>" + MessageService.escape(buyer.getName())
                    + "</white> bought your showroom vehicle <gold>" + MessageService.escape(name) + "</gold> for <gold>" + priceStr + "</gold>!"));
        }
    }

    /** Admin lag-mitigation toggle hiding or restoring all showroom displays and floating signboards. */
    public int setShowroomsHidden(boolean hide) {
        boolean wasHidden = isHidden();
        this.hidden = hide;
        save();
        boolean nowHidden = isHidden();
        if (wasHidden == nowHidden) {
            return 0;
        }
        return applyHiddenStateChange(nowHidden);
    }

    /**
     * Automatic lag-mitigation hide toggle (does NOT persist to disk and never overrides a manual
     * {@code /cvadmin showroom hide} once TPS recovers).
     */
    public int setAutoHiddenForLag(boolean autoHide) {
        boolean wasHidden = isHidden();
        this.autoHiddenForLag = autoHide;
        boolean nowHidden = isHidden();
        if (wasHidden == nowHidden) {
            return 0;
        }
        return applyHiddenStateChange(nowHidden);
    }

    private int applyHiddenStateChange(boolean hide) {
        int affected = 0;
        if (hide) {
            for (UUID vid : new ArrayList<>(signDisplayByVehicle.keySet())) {
                removeSignboard(vid);
            }
            for (UUID vid : new ArrayList<>(signInteractionByVehicle.keySet())) {
                removeSignboard(vid);
            }
            for (ActiveVehicle av : new ArrayList<>(vehicleManager.getActiveVehicles())) {
                if (av.isShowroomDisplay() || isListed(av.getVehicleUuid())) {
                    vehicleManager.forceDespawnVehicle(av.getVehicleUuid(), VehicleDespawnEvent.DespawnReason.ADMIN_REMOVED, false);
                    affected++;
                }
            }
        } else {
            affected = spawnAllLoaded();
        }
        return affected;
    }

    /** Releases transient signboard maps & entities when a showroom chunk unloads without deleting the listing. */
    public void unloadForVehicle(UUID vehicleUuid) {
        if (vehicleUuid != null) {
            removeSignboard(vehicleUuid);
        }
    }

    public int spawnAllLoaded() {
        if (isHidden() || Bukkit.getServer() == null) return 0;
        int count = 0;
        for (ShowroomListing l : listingsByVehicle.values()) {
            World w = Bukkit.getWorld(l.worldName());
            if (w == null || !w.isChunkLoaded(Location.locToBlock(l.x()) >> 4, Location.locToBlock(l.z()) >> 4)) continue;
            if (ensureListingSpawned(l, w)) count++;
        }
        return count;
    }

    public void spawnForChunk(Chunk chunk) {
        if (isHidden() || chunk == null || listingsByVehicle.isEmpty()) return;
        java.util.Set<UUID> ids = listingsByChunk.get(chunkKey(chunk.getWorld().getName(), chunk.getX(), chunk.getZ()));
        if (ids == null || ids.isEmpty()) return;
        for (UUID vid : new ArrayList<>(ids)) {
            ShowroomListing l = listingsByVehicle.get(vid);
            if (l == null) {
                removeListingChunkIndex(vid);
                continue;
            }
            ensureListingSpawned(l, chunk.getWorld());
        }
    }

    private boolean ensureListingSpawned(ShowroomListing l, World world) {
        OwnedVehicle ov = vehicleManager.getOwnedVehicle(l.vehicleUuid()).orElse(null);
        if (ov == null) return false;
        ActiveVehicle av = vehicleManager.getActiveVehicle(l.vehicleUuid()).orElse(null);
        if (av == null) {
            Location loc = new Location(world, l.x(), l.y(), l.z(), l.yaw(), 0f);
            av = vehicleManager.spawnVehicle(ov, loc, null).orElse(null);
        }
        if (av == null) return false;
        av.setShowroomDisplay(true);
        av.setShowroomPrice(l.price());
        spawnSignboard(l, av);
        return true;
    }

    private void spawnSignboard(ShowroomListing l, ActiveVehicle av) {
        removeSignboard(l.vehicleUuid());
        World world = av.getLocation().getWorld();
        if (world == null || Bukkit.getServer() == null) return;
        OwnedVehicle ov = av.getOwnedVehicle();
        VehicleTemplate tpl = av.getTemplate();
        String name = ov.getCustomName() != null ? ov.getCustomName() : (tpl != null ? tpl.displayName() : ov.getTemplateId());
        String priceStr = economy != null ? economy.format(l.price()) : String.format("$%.2f", l.price());
        String seller = l.corpName() != null ? "corp:" + l.corpName()
                : String.valueOf(Bukkit.getOfflinePlayer(l.sellerUuid()).getName());
        double height = Math.max(2.3, tpl != null ? tpl.stats().hitboxHeight() + 0.65 : 2.5);
        Location signLoc = av.getLocation().clone().add(0, height, 0);

        String signText = "<gold><bold>[FOR SALE]</bold></gold>\n"
                + "<white>" + MessageService.escape(name) + "</white> <gray>(" + MessageService.escape(ov.getLicensePlate()) + ")</gray>\n"
                + "<green><bold>" + priceStr + "</bold></green>\n"
                + "<aqua>" + MessageService.escape(seller) + "</aqua>\n"
                + "<yellow>Click to Inspect / Buy</yellow>";

        TextDisplay td = world.spawn(signLoc, TextDisplay.class, d -> {
            d.setPersistent(false);
            d.setBillboard(Display.Billboard.CENTER);
            d.setBackgroundColor(Color.fromARGB(185, 16, 20, 28));
            d.setAlignment(TextDisplay.TextAlignment.CENTER);
            d.setDisplayWidth(2.8f);
            d.setDisplayHeight(2.0f);
            d.setViewRange(0.32f);
            d.text(MM.deserialize(signText));
        });
        Interaction hit = world.spawn(signLoc.clone().subtract(0, 0.45, 0), Interaction.class, inter -> {
            inter.setPersistent(false);
            inter.setInteractionWidth(1.6f);
            inter.setInteractionHeight(1.1f);
            inter.setResponsive(true);
        });
        signDisplayByVehicle.put(l.vehicleUuid(), td.getUniqueId());
        signInteractionByVehicle.put(l.vehicleUuid(), hit.getUniqueId());
        interactionToVehicle.put(hit.getUniqueId(), l.vehicleUuid());
    }

    public void removeSignboard(UUID vehicleUuid) {
        UUID tdId = signDisplayByVehicle.remove(vehicleUuid);
        if (tdId != null && Bukkit.getServer() != null) {
            Entity e = Bukkit.getEntity(tdId);
            if (e != null) e.remove();
        }
        UUID hitId = signInteractionByVehicle.remove(vehicleUuid);
        if (hitId != null) {
            interactionToVehicle.remove(hitId);
            if (Bukkit.getServer() != null) {
                Entity e = Bukkit.getEntity(hitId);
                if (e != null) e.remove();
            }
        }
    }

    public java.util.Map<UUID, UUID> getSignDisplayMapView() {
        return Collections.unmodifiableMap(signDisplayByVehicle);
    }

    public void cleanupEntities() {
        for (UUID vid : new ArrayList<>(signDisplayByVehicle.keySet())) {
            removeSignboard(vid);
        }
        for (UUID vid : new ArrayList<>(signInteractionByVehicle.keySet())) {
            removeSignboard(vid);
        }
    }
}
