package net.aurelia.events;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.command.*;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public final class AureliaEvents extends JavaPlugin implements Listener, CommandExecutor {
    private final LinkedHashSet<UUID> queue = new LinkedHashSet<>();
    private final Set<UUID> participants = ConcurrentHashMap.newKeySet();
    private final Map<UUID, SavedInventory> saved = new ConcurrentHashMap<>();
    private UUID champion;
    private UUID challenger;
    private boolean registration;
    private boolean running;
    private int registrationLeft;
    private int minutesLeft;
    private Location arena;
    private Location spawn;
    private ScheduledTask ticker;

    @Override public void onEnable() {
        saveDefaultConfig();
        loadLocations();
        getServer().getPluginManager().registerEvents(this, this);
        Objects.requireNonNull(getCommand("etkinlik")).setExecutor(this);
        minutesLeft = Math.max(1, getConfig().getInt("settings.interval-minutes", 90));
        ticker = getServer().getGlobalRegionScheduler().runAtFixedRate(this, task -> tick(), 20L, 1200L);
        getLogger().info("AureliaEvents enabled (Java 25 / Folia support).");
    }

    @Override public void onDisable() {
        if (ticker != null) ticker.cancel();
        for (UUID id : new HashSet<>(participants)) restoreAndReturn(id, false);
    }

    private void tick() {
        if (registration) {
            if (--registrationLeft <= 0) startTournament();
            return;
        }
        if (running) return;
        if (--minutesLeft <= 0) openRegistration();
    }

    private void openRegistration() {
        registration = true;
        registrationLeft = Math.max(10, getConfig().getInt("settings.registration-seconds", 60));
        queue.clear();
        Bukkit.broadcastMessage(msg("registration"));
        getServer().getGlobalRegionScheduler().runDelayed(this, task -> {
            if (registration) startTournament();
        }, registrationLeft * 20L);
    }

    private void startTournament() {
        if (!registration) return;
        registration = false;
        if (queue.size() < 2) {
            Bukkit.broadcastMessage(msg("not-enough"));
            minutesLeft = Math.max(1, getConfig().getInt("settings.interval-minutes", 90));
            queue.clear();
            return;
        }
        if (arena == null || spawn == null) {
            Bukkit.broadcastMessage("§c[AureliaEvents] Arena ve spawn konumu ayarlanmamış. Yetkili: /etkinlik arenaayarla ve /etkinlik spawnayarla");
            queue.clear();
            minutesLeft = Math.max(1, getConfig().getInt("settings.interval-minutes", 90));
            return;
        }
        running = true;
        champion = null;
        challenger = null;
        nextDuel();
    }

    private void nextDuel() {
        UUID next = pollOnline();
        if (next == null) {
            finish(champion);
            return;
        }
        if (champion == null || !isOnline(champion)) {
            champion = next;
            UUID second = pollOnline();
            if (second == null) { finish(champion); return; }
            challenger = second;
        } else {
            challenger = next;
        }
        teleportForDuel(champion, challenger);
        giveStick(champion);
        giveStick(challenger);
        Bukkit.broadcastMessage("§b[SUMO] §f" + name(champion) + " §7vs §f" + name(challenger) + " §7- Başlasın!");
    }

    private UUID pollOnline() {
        while (!queue.isEmpty()) {
            UUID id = queue.iterator().next(); queue.remove(id);
            if (isOnline(id)) return id;
        }
        return null;
    }

    private void teleportForDuel(UUID a, UUID b) {
        Location c = arena.clone();
        double r = Math.max(2, getConfig().getDouble("settings.arena-radius", 8) * 0.55);
        Location la = c.clone().add(-r, 1, 0); la.setDirection(new Vector(1, 0, 0));
        Location lb = c.clone().add(r, 1, 0); lb.setDirection(new Vector(-1, 0, 0));
        Player pa = Bukkit.getPlayer(a), pb = Bukkit.getPlayer(b);
        if (pa != null) { saveInventory(pa); pa.teleportAsync(la); }
        if (pb != null) { saveInventory(pb); pb.teleportAsync(lb); }
    }

    private void saveInventory(Player p) {
        saved.computeIfAbsent(p.getUniqueId(), id -> new SavedInventory(p.getInventory().getContents(), p.getInventory().getArmorContents(), p.getInventory().getItemInOffHand()));
        p.getInventory().clear(); p.getInventory().setArmorContents(new ItemStack[4]); p.getInventory().setItemInOffHand(null);
        participants.add(p.getUniqueId());
    }

    private void giveStick(UUID id) {
        Player p = Bukkit.getPlayer(id); if (p == null) return;
        ItemStack stick = new ItemStack(Material.STICK);
        ItemMeta meta = stick.getItemMeta();
        meta.setDisplayName(color(getConfig().getString("settings.stick-name", "&b&lSUMO SOPASI")));
        meta.setLore(List.of("§7Hasar vermez.", "§7Rakibini sadece geri iter."));
        meta.addEnchant(Enchantment.KNOCKBACK, 2, true);
        meta.setUnbreakable(true);
        stick.setItemMeta(meta);
        p.getInventory().setItem(0, stick);
        p.updateInventory();
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player p && participants.contains(p.getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onHit(EntityDamageByEntityEvent event) {
        if (!(event.getDamager() instanceof Player attacker) || !(event.getEntity() instanceof Player target)) return;
        if (!isDuelPair(attacker.getUniqueId(), target.getUniqueId())) return;
        event.setCancelled(true);
        Vector direction = target.getLocation().toVector().subtract(attacker.getLocation().toVector()).setY(0);
        if (direction.lengthSquared() < 0.001) direction = attacker.getLocation().getDirection().multiply(-1).setY(0);
        direction.normalize().multiply(getConfig().getDouble("settings.knockback-strength", 1.45));
        direction.setY(getConfig().getDouble("settings.knockback-y", 0.28));
        target.setVelocity(direction);
    }

    private boolean isDuelPair(UUID a, UUID b) {
        return running && ((Objects.equals(a, champion) && Objects.equals(b, challenger)) || (Objects.equals(b, champion) && Objects.equals(a, challenger)));
    }

    @EventHandler public void onMove(PlayerMoveEvent event) {
        if (!running || event.getTo() == null || !participants.contains(event.getPlayer().getUniqueId())) return;
        Player p = event.getPlayer();
        if (!Objects.equals(p.getUniqueId(), champion) && !Objects.equals(p.getUniqueId(), challenger)) return;
        if (arena == null) return;
        Location to = event.getTo();
        double radius = getConfig().getDouble("settings.arena-radius", 8) + 0.75;
        boolean fell = to.getY() < arena.getY() - 2.5;
        boolean outside = to.getWorld() != arena.getWorld() || to.distanceSquared(arena) > radius * radius + 25;
        if (fell || outside) eliminate(p.getUniqueId());
    }

    private void eliminate(UUID loser) {
        if (!running || (!Objects.equals(loser, champion) && !Objects.equals(loser, challenger))) return;
        UUID winner = Objects.equals(loser, champion) ? challenger : champion;
        Bukkit.broadcastMessage("§c[SUMO] §f" + name(loser) + " §7elendi! §a" + name(winner) + " §7devam ediyor.");
        restoreAndReturn(loser, true);
        champion = winner;
        challenger = null;
        getServer().getGlobalRegionScheduler().runDelayed(this, task -> nextDuel(), 40L);
    }

    private void finish(UUID winner) {
        if (winner != null && isOnline(winner)) Bukkit.broadcastMessage(msg("winner").replace("{player}", name(winner)));
        else Bukkit.broadcastMessage("§e[SUMO] Etkinlik sona erdi.");
        for (UUID id : new HashSet<>(participants)) restoreAndReturn(id, true);
        queue.clear(); participants.clear(); saved.clear(); champion = null; challenger = null;
        running = false; registration = false;
        minutesLeft = Math.max(1, getConfig().getInt("settings.interval-minutes", 90));
    }

    private void restoreAndReturn(UUID id, boolean toSpawn) {
        Player p = Bukkit.getPlayer(id);
        SavedInventory inv = saved.remove(id);
        participants.remove(id);
        if (p == null) return;
        if (inv != null) {
            p.getInventory().clear(); p.getInventory().setContents(inv.contents());
            p.getInventory().setArmorContents(inv.armor()); p.getInventory().setItemInOffHand(inv.offhand());
            p.updateInventory();
        }
        if (toSpawn && spawn != null) p.teleportAsync(spawn);
    }

    @EventHandler public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        if (participants.contains(id)) {
            if (Objects.equals(id, champion)) eliminateChampionQuit();
            else if (Objects.equals(id, challenger)) eliminate(id);
            else { queue.remove(id); restoreAndReturn(id, false); }
        }
    }
    private void eliminateChampionQuit() {
        UUID old = champion; champion = challenger; challenger = null;
        if (old != null) { saved.remove(old); participants.remove(old); }
        getServer().getGlobalRegionScheduler().runDelayed(this, task -> nextDuel(), 20L);
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            sender.sendMessage("§b§lAURELIA EVENTS §8- §fKomutlar: /etkinlik katıl, ayrıl, durum");
            if (sender.hasPermission("aureliaevents.admin")) sender.sendMessage("§7Admin: arenaayarla, spawnayarla, arenakur, başlat, bitir");
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("katıl")) {
            if (!(sender instanceof Player p)) { sender.sendMessage("Oyuncu olmalısın."); return true; }
            if (!registration) { p.sendMessage("§cŞu anda kayıt açık değil."); return true; }
            if (queue.contains(p.getUniqueId()) || participants.contains(p.getUniqueId())) { p.sendMessage(msg("already-joined")); return true; }
            queue.add(p.getUniqueId()); p.sendMessage(msg("joined") + " §7Sıra: §f" + queue.size()); return true;
        }
        if (sub.equals("ayrıl")) {
            if (sender instanceof Player p && queue.remove(p.getUniqueId())) p.sendMessage("§aEtkinlik kuyruğundan ayrıldın.");
            else sender.sendMessage("§cKuyrukta değilsin."); return true;
        }
        if (sub.equals("durum")) {
            sender.sendMessage("§bSUMO §8| §fKayıt: " + (registration ? "§aAçık" : "§cKapalı") + " §8| §fKuyruk: §b" + queue.size() + " §8| §fEtkinlik: " + (running ? "§aDevam ediyor" : "§cKapalı")); return true;
        }
        if (!sender.hasPermission("aureliaevents.admin")) { sender.sendMessage("§cYetkin yok."); return true; }
        if (sub.equals("arenaayarla") || sub.equals("spawnayarla")) {
            if (!(sender instanceof Player p)) { sender.sendMessage("Oyuncu olmalısın."); return true; }
            if (sub.equals("arenaayarla")) { arena = p.getLocation().getBlock().getLocation().add(0.5, 0, 0.5); getConfig().set("locations.arena", serialize(arena)); sender.sendMessage("§aArena merkezi ayarlandı."); }
            else { spawn = p.getLocation(); getConfig().set("locations.spawn", serialize(spawn)); sender.sendMessage("§aEtkinlik spawn konumu ayarlandı."); }
            saveConfig(); return true;
        }
        if (sub.equals("arenakur")) { buildArena(sender); return true; }
        if (sub.equals("başlat") || sub.equals("baslat")) { if (!registration) { registration = true; registrationLeft = 10; } startTournament(); sender.sendMessage("§aEtkinlik başlatma isteği gönderildi."); return true; }
        if (sub.equals("bitir")) { finish(null); sender.sendMessage("§aEtkinlik bitirildi."); return true; }
        sender.sendMessage("§cBilinmeyen komut."); return true;
    }

    private void buildArena(CommandSender sender) {
        if (!(sender instanceof Player p)) { sender.sendMessage("Oyuncu olmalısın."); return; }
        Location center = p.getLocation().getBlock().getLocation();
        int radius = Math.max(3, getConfig().getInt("settings.arena-radius", 8));
        Material material = Material.matchMaterial(getConfig().getString("settings.platform-material", "PACKED_ICE"));
        if (material == null || !material.isBlock()) material = Material.PACKED_ICE;
        Material finalMaterial = material;
        int y = center.getBlockY() - 1;
        for (int x = -radius; x <= radius; x++) for (int z = -radius; z <= radius; z++) {
            if (x*x + z*z <= radius*radius) {
                Location blockLoc = new Location(center.getWorld(), center.getBlockX()+x, y, center.getBlockZ()+z);
                getServer().getRegionScheduler().run(this, blockLoc, task -> blockLoc.getBlock().setType(finalMaterial, false));
            }
        }
        arena = center.clone().add(0.5, 0, 0.5);
        getConfig().set("locations.arena", serialize(arena)); saveConfig();
        sender.sendMessage("§aBuz arena oluşturuldu ve merkezi ayarlandı. Yarıçap: " + radius);
    }

    private void loadLocations() { arena = deserialize(getConfig().getConfigurationSection("locations.arena")); spawn = deserialize(getConfig().getConfigurationSection("locations.spawn")); }
    private Map<String,Object> serialize(Location l) { Map<String,Object> m = new HashMap<>(); m.put("world", l.getWorld().getName()); m.put("x", l.getX()); m.put("y", l.getY()); m.put("z", l.getZ()); m.put("yaw", l.getYaw()); m.put("pitch", l.getPitch()); return m; }
    private Location deserialize(org.bukkit.configuration.ConfigurationSection s) { if (s == null) return null; World w = Bukkit.getWorld(s.getString("world", "")); return w == null ? null : new Location(w, s.getDouble("x"), s.getDouble("y"), s.getDouble("z"), (float)s.getDouble("yaw"), (float)s.getDouble("pitch")); }
    private String msg(String key) { return color(getConfig().getString("messages.prefix", "&b&lAURELIA &8» &r") + getConfig().getString("messages."+key, "")); }
    private String color(String s) { return ChatColor.translateAlternateColorCodes('&', s == null ? "" : s); }
    private boolean isOnline(UUID id) { return id != null && Bukkit.getPlayer(id) != null; }
    private String name(UUID id) { Player p = id == null ? null : Bukkit.getPlayer(id); return p == null ? "Oyuncu" : p.getName(); }
    private record SavedInventory(ItemStack[] contents, ItemStack[] armor, ItemStack offhand) {
        SavedInventory { contents = cloneItems(contents); armor = cloneItems(armor); offhand = offhand == null ? null : offhand.clone(); }
        private static ItemStack[] cloneItems(ItemStack[] items) { return items == null ? new ItemStack[0] : Arrays.stream(items).map(i -> i == null ? null : i.clone()).toArray(ItemStack[]::new); }
    }
}
