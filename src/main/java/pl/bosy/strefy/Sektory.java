package pl.bosy.strefy;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.boss.*;
import org.bukkit.command.*;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.util.Vector;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.*;
import org.bukkit.event.vehicle.VehicleMoveEvent;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.*;

class Sektory implements Listener {
    private final JavaPlugin plugin;

    Sektory(JavaPlugin plugin) { this.plugin = plugin; }

    private FileConfiguration getConfig() { return plugin.getConfig(); }
    private org.bukkit.Server getServer() { return plugin.getServer(); }
    private void saveConfig() { plugin.saveConfig(); }
    private static final int SEKTORY = 5;
    private static final int STREFA = 15;
    private static final int SKOK = 25; // ile kratek za linię tepie
    private static final long WALKA_MS = 30_000;
    private final Map<UUID, Long> walka = new HashMap<>();
    private static final int PASEK_OD = 25; // od ilu kratek widać pasek
    private final Map<UUID, BossBar> paski = new HashMap<>();
    private final Map<UUID, Long> komunikaty = new HashMap<>();

    void start() {
        getServer().getPluginManager().registerEvents(this, plugin);
        // po załadowaniu wszystkich światów
        getServer().getScheduler().runTask(plugin, this::ustawGranice);
        getServer().getScheduler().runTaskTimer(plugin, this::odswiezPaski, 20L, 5L);
        getServer().getScheduler().runTaskTimer(plugin, this::pokazSciany, 20L, 2L);
    }

    void stop() {
        paski.values().forEach(BossBar::removeAll);
        paski.clear();
        Bukkit.getOnlinePlayers().forEach(p -> p.setWorldBorder(null));
        sciany.clear();
    }

    private World swiat(String klucz) {
        return Bukkit.getWorld(getConfig().getString("swiaty." + klucz, ""));
    }

    private double cx() { return getConfig().getDouble("srodek.x"); }
    private double cz() { return getConfig().getDouble("srodek.z"); }
    private double polowa(String klucz) { return getConfig().getDouble("rozmiar." + klucz) / 2; }

    private double polowaZ() {
        return getConfig().isSet("rozmiar.swiat_z") ? polowa("swiat_z") : polowa("swiat");
    }

    private boolean prostokat() { return polowaZ() != polowa("swiat"); }

    private boolean pozaBorderem(Location l) {
        return l.getWorld().equals(swiat("glowny")) && prostokat()
                && (Math.abs(l.getX() - cx()) > polowa("swiat") || Math.abs(l.getZ() - cz()) > polowaZ());
    }

    private void ustawGranice() {
        // border gry jest kwadratem, wiec bierzemy dluzszy bok; krotszy pilnuje plugin
        granica(swiat("glowny"), Math.max(polowa("swiat"), polowaZ()) * 2);
        boolean auto = getConfig().getBoolean("nether_auto");
        granica(swiat("nether"), auto ? Math.min(polowa("swiat"), polowaZ()) / 4 : polowa("nether") * 2);
        granica(swiat("end"), polowa("end") * 2);
    }

    private void granica(World w, double rozmiar) {
        if (w == null) return;
        WorldBorder b = w.getWorldBorder();
        if (w.equals(swiat("end"))) b.setCenter(0, 0);
        else if (w.equals(swiat("nether"))) b.setCenter(cx() / 8, cz() / 8);
        else b.setCenter(cx(), cz());
        b.setSize(rozmiar);
    }

    // ---------- sektory ----------
    private static double lerp(double a, double b, double t) { return a + (b - a) * t; }

    /** Linia i (0 = krawędź spawnu): {środek x, środek z, połowa szerokości x, połowa długości z} */
    private double[] linia(int i) {
        double t = (double) i / SEKTORY;
        return new double[]{
                lerp(getConfig().getDouble("spawn.x"), cx(), t),
                lerp(getConfig().getDouble("spawn.z"), cz(), t),
                lerp(polowa("spawn"), polowa("swiat"), t),
                lerp(polowa("spawn_z"), polowaZ(), t)};
    }

    /** ujemne = w środku linii, dodatnie = na zewnątrz */
    private double odLinii(Location l, int i) {
        double[] k = linia(i);
        return Math.max(Math.abs(l.getX() - k[0]) - k[2], Math.abs(l.getZ() - k[1]) - k[3]);
    }

    private int sektor(Location l) {
        int s = 0;
        while (s < SEKTORY && odLinii(l, s) > 0) s++;
        return s;
    }

    private boolean aktywne() { return getConfig().getBoolean("sektory_wlaczone", true); }

    private boolean przyGranicy(Location l) {
        if (!aktywne()) return false;
        if (!l.getWorld().equals(swiat("glowny"))) return false;
        for (int i = 0; i < SEKTORY; i++)
            if (Math.abs(odLinii(l, i)) <= STREFA) return true;
        return false;
    }

    private boolean chronione(Location l) {
        return naSpawnie(l) || przyGranicy(l);
    }

    // ---------- pasek u góry ----------
    private void odswiezPaski() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            Location l = p.getLocation();
            int linia = -1;
            double min = PASEK_OD;
            if (aktywne() && l.getWorld().equals(swiat("glowny"))) {
                for (int i = 0; i < SEKTORY; i++) {
                    double d = Math.abs(odLinii(l, i));
                    if (d <= min) { min = d; linia = i; }
                }
            }
            BossBar pasek = paski.get(p.getUniqueId());
            if (linia < 0) {
                if (pasek != null) pasek.setVisible(false);
                continue;
            }
            if (pasek == null) {
                pasek = Bukkit.createBossBar("", BarColor.PURPLE, BarStyle.SOLID);
                pasek.addPlayer(p);
                paski.put(p.getUniqueId(), pasek);
            }
            int cel = sektor(l) <= linia ? linia + 1 : linia;
            pasek.setTitle("§d" + nazwa(cel) + " §fza " + (int) Math.ceil(min) + " kratek");
            pasek.setProgress(Math.max(0, Math.min(1, min / PASEK_OD)));
            pasek.setVisible(true);
        }
    }

    // ---------- ściana jak border świata ----------
    private static final double BOK = 10000; // duży kwadrat, gracz widzi tylko jeden jego bok
    private final Map<UUID, WorldBorder> sciany = new HashMap<>();

    private void pokazSciany() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            Location l = p.getLocation();
            int linia = -1;
            double min = PASEK_OD + 1;
            if (l.getWorld().equals(swiat("glowny"))) {
                for (int i = 0; i <= SEKTORY; i++) {
                    if (i < SEKTORY ? !aktywne() : !prostokat()) continue;
                    double d = Math.abs(odLinii(l, i));
                    if (d <= min) { min = d; linia = i; }
                }
            }
            if (linia < 0) {
                if (sciany.remove(p.getUniqueId()) != null) p.setWorldBorder(null);
                continue;
            }

            double[] k = linia(linia);
            double dx = l.getX() - k[0], dz = l.getZ() - k[1];
            boolean bokX = Math.abs(dx) - k[2] >= Math.abs(dz) - k[3];
            boolean wSrodku = odLinii(l, linia) <= 0;
            double znak = Math.copySign(1, bokX ? dx : dz);
            double krawedz = (bokX ? k[0] : k[1]) + znak * (bokX ? k[2] : k[3]);
            double strona = wSrodku ? -znak : znak; // po której stronie ściany stoi gracz

            double srodek = krawedz + strona * BOK / 2;
            double wzdluz = Math.round((bokX ? l.getZ() : l.getX()) / 1000) * 1000.0;
            double nx = bokX ? srodek : wzdluz, nz = bokX ? wzdluz : srodek;

            WorldBorder b = sciany.get(p.getUniqueId());
            if (b == null || b.getCenter().getX() != nx || b.getCenter().getZ() != nz) {
                b = Bukkit.createWorldBorder();
                b.setCenter(nx, nz);
                b.setSize(BOK);
                b.setWarningDistance(0);
                sciany.put(p.getUniqueId(), b);
                p.setWorldBorder(b);
            }

            // ściana zatrzymuje gracza, więc dotknięcie jej liczy się jako przejście
            if (min <= 0.8 && linia < SEKTORY) {
                Location za = l.clone();
                double poDrugiej = krawedz - strona * 0.5;
                if (bokX) za.setX(poDrugiej); else za.setZ(poDrugiej);
                przekroczenie(p, l, za);
            }
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        BossBar pasek = paski.remove(e.getPlayer().getUniqueId());
        if (pasek != null) pasek.removeAll();
        sciany.remove(e.getPlayer().getUniqueId());
    }

    private String nazwa(int s) { return s == 0 ? "Spawn" : "Sektor " + s; }

    private void przekroczenie(Player p, Location z, Location na) {
        if (!aktywne()) return;
        if (!na.getWorld().equals(swiat("glowny")) || !z.getWorld().equals(na.getWorld())) return;
        int a = sektor(z), b = sektor(na);
        if (a == b) return;

        boolean naZewnatrz = b > a;
        if (wWalce(p)) {
            wiadomosc(p, "§cJesteś w walce, nie możesz zmienić sektora!");
            odbij(p, z, naZewnatrz ? a : a - 1, naZewnatrz);
            return;
        }
        double[] k = linia(naZewnatrz ? a : a - 1);
        double przesun = naZewnatrz ? SKOK : -SKOK;
        double celX = k[2] + przesun, celZ = k[3] + przesun;
        double dx = na.getX() - k[0], dz = na.getZ() - k[1];

        if (naZewnatrz) {
            if (Math.abs(dx) - k[2] >= Math.abs(dz) - k[3]) dx = Math.copySign(celX, dx);
            else dz = Math.copySign(celZ, dz);
        } else {
            dx = Math.max(-celX, Math.min(celX, dx));
            dz = Math.max(-celZ, Math.min(celZ, dz));
        }

        int x = (int) Math.floor(k[0] + dx), zz = (int) Math.floor(k[1] + dz);
        Location dokad = bezpieczne(na, x, zz, b > a ? a + 1 : a - 1);
        if (dokad == null) {
            wiadomosc(p, "§cPo drugiej stronie nie ma bezpiecznego miejsca, przejdź gdzie indziej.");
            odbij(p, z, naZewnatrz ? a : a - 1, naZewnatrz);
            return;
        }

        Location finalny = dokad;
        getServer().getScheduler().runTask(plugin, () -> {
            if (!p.isOnline() || wWalce(p)) return;
            p.leaveVehicle();
            p.setFallDistance(0);
            p.teleport(finalny);
            p.setNoDamageTicks(60);
            p.sendTitle("§d" + nazwa(sektor(finalny)), "", 5, 30, 10);
        });
    }

    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        if (e instanceof PlayerTeleportEvent) return;
        odbijOdBorderu(e.getPlayer(), e.getTo());
        if (pozaBorderem(e.getTo()) && !pozaBorderem(e.getFrom())) {
            e.setTo(e.getFrom().clone());
            return;
        }
        if (!e.hasChangedBlock()) return;
        Player p = e.getPlayer();
        if (aktywne() && wWalce(p) && e.getTo().getWorld().equals(swiat("glowny")) && sektor(e.getFrom()) != sektor(e.getTo())) {
            Location z = e.getFrom().clone();
            int a = sektor(z);
            boolean naZewnatrz = sektor(e.getTo()) > a;
            e.setTo(z);
            wiadomosc(p, "§cJesteś w walce, nie możesz zmienić sektora!");
            odbij(p, z, naZewnatrz ? a : a - 1, naZewnatrz);
            return;
        }
        przekroczenie(p, e.getFrom(), e.getTo());
    }

    @EventHandler
    public void onVehicle(VehicleMoveEvent e) {
        for (Entity pas : e.getVehicle().getPassengers())
            if (pas instanceof Player p) {
                if (pozaBorderem(e.getTo()) && !pozaBorderem(e.getFrom())) {
                    Location z = e.getFrom().clone();
                    getServer().getScheduler().runTask(plugin, () -> { p.leaveVehicle(); p.teleport(z); });
                    continue;
                }
                if (aktywne() && wWalce(p) && sektor(e.getFrom()) != sektor(e.getTo())) {
                    Location z = e.getFrom().clone();
                    getServer().getScheduler().runTask(plugin, () -> { p.leaveVehicle(); p.teleport(z); });
                } else przekroczenie(p, e.getFrom(), e.getTo());
            }
    }

    // ---------- bezpieczne miejsce ----------
    private static final Set<Material> GROZNE = Set.of(Material.LAVA, Material.FIRE, Material.SOUL_FIRE,
            Material.MAGMA_BLOCK, Material.CACTUS, Material.CAMPFIRE, Material.SOUL_CAMPFIRE,
            Material.POWDER_SNOW, Material.SWEET_BERRY_BUSH, Material.WITHER_ROSE, Material.POINTED_DRIPSTONE);

    /** Szuka miejsca na powierzchni w docelowym sektorze, do 16 kratek od punktu. null = brak */
    private Location bezpieczne(Location na, int x, int z, int docelowy) {
        World w = na.getWorld();
        for (int r = 0; r <= 16; r += 2) {
            for (int ox = -r; ox <= r; ox += 2) {
                for (int oz = -r; oz <= r; oz += 2) {
                    if (Math.max(Math.abs(ox), Math.abs(oz)) != r) continue;
                    Block pod = w.getHighestBlockAt(x + ox, z + oz, HeightMap.MOTION_BLOCKING);
                    Block nogi = pod.getRelative(0, 1, 0), glowa = pod.getRelative(0, 2, 0);
                    if (pod.getY() <= w.getMinHeight()) continue; // pustka
                    if (!pod.getType().isSolid() && pod.getType() != Material.WATER) continue;
                    if (GROZNE.contains(pod.getType()) || GROZNE.contains(nogi.getType())
                            || GROZNE.contains(glowa.getType())) continue;
                    if (!nogi.isPassable() || !glowa.isPassable()) continue;
                    Location l = new Location(w, x + ox + 0.5, pod.getY() + 1, z + oz + 0.5, na.getYaw(), na.getPitch());
                    if (sektor(l) == docelowy && !pozaBorderem(l) && w.getWorldBorder().isInside(l)) return l;
                }
            }
        }
        return null;
    }

    // ---------- walka i odbijanie ----------
    private boolean wWalce(Player p) {
        return walka.getOrDefault(p.getUniqueId(), 0L) > System.currentTimeMillis();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onWalka(EntityDamageByEntityEvent e) {
        if (!(e.getEntity() instanceof Player ofiara)) return;
        Entity kto = e.getDamager();
        if (kto instanceof Projectile pocisk && pocisk.getShooter() instanceof Player strzelec) kto = strzelec;
        if (!(kto instanceof Player atakujacy) || atakujacy.equals(ofiara)) return;
        long koniec = System.currentTimeMillis() + WALKA_MS;
        walka.put(ofiara.getUniqueId(), koniec);
        walka.put(atakujacy.getUniqueId(), koniec);
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent e) {
        walka.remove(e.getEntity().getUniqueId());
    }

    /** W walce nie da się też przeskoczyć linii perłą, owocem ani komendą */
    @EventHandler(ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent e) {
        if (pozaBorderem(e.getTo()) && !e.getPlayer().hasPermission("bosysektory.admin")) {
            e.setCancelled(true);
            return;
        }
        var powod = e.getCause();
        if (powod == PlayerTeleportEvent.TeleportCause.PLUGIN || powod == PlayerTeleportEvent.TeleportCause.UNKNOWN
                || powod == PlayerTeleportEvent.TeleportCause.END_PORTAL
                || powod == PlayerTeleportEvent.TeleportCause.NETHER_PORTAL) return;
        Player p = e.getPlayer();
        if (!aktywne() || !wWalce(p) || !e.getFrom().getWorld().equals(swiat("glowny"))) return;
        if (!e.getTo().getWorld().equals(e.getFrom().getWorld()) || sektor(e.getFrom()) != sektor(e.getTo())) {
            e.setCancelled(true);
            wiadomosc(p, "§cJesteś w walce, nie możesz zmienić sektora!");
        }
    }

    private void odbij(Player p, Location z, int nrLinii, boolean szedlNaZewnatrz) {
        double[] k = linia(nrLinii);
        double dx = z.getX() - k[0], dz = z.getZ() - k[1];
        double sila = szedlNaZewnatrz ? -0.6 : 0.6;
        Vector v = new Vector(0, 0.25, 0);
        if (Math.abs(dx) - k[2] >= Math.abs(dz) - k[3]) v.setX(Math.copySign(1, dx) * sila);
        else v.setZ(Math.copySign(1, dz) * sila);
        getServer().getScheduler().runTask(plugin, () -> p.setVelocity(v));
    }

    private void odbijOdBorderu(Player p, Location l) {
        WorldBorder b = l.getWorld().getWorldBorder();
        double dx = l.getX() - b.getCenter().getX(), dz = l.getZ() - b.getCenter().getZ();
        double krawX = b.getSize() / 2 - 1.5, krawZ = krawX;
        if (l.getWorld().equals(swiat("glowny"))) {
            krawX = polowa("swiat") - 1.5;
            krawZ = polowaZ() - 1.5;
        }
        if (Math.abs(dx) < krawX && Math.abs(dz) < krawZ) return;
        Vector v = new Vector(0, 0.2, 0);
        if (Math.abs(dx) >= krawX) v.setX(-Math.copySign(0.6, dx));
        if (Math.abs(dz) >= krawZ) v.setZ(-Math.copySign(0.6, dz));
        getServer().getScheduler().runTask(plugin, () -> p.setVelocity(v));
    }

    // ---------- zakaz niszczenia i budowania przy granicy ----------
    private boolean zablokuj(Player p, Location l) {
        if (p.hasPermission("bosysektory.admin")) return false;
        if (pozaBorderem(l)) return true;
        if (!chronione(l)) return false;
        wiadomosc(p, naSpawnie(l) ? "§cNa spawnie nie można niszczyć ani budować." : "§cNie możesz tego robić przy granicy sektora.");
        return true;
    }

    @EventHandler(ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        if (zablokuj(e.getPlayer(), e.getBlock().getLocation())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        if (zablokuj(e.getPlayer(), e.getBlock().getLocation())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onBucket(PlayerBucketEmptyEvent e) {
        if (zablokuj(e.getPlayer(), e.getBlock().getLocation())) e.setCancelled(true);
    }

    @EventHandler
    public void onEntityExplode(EntityExplodeEvent e) {
        e.blockList().removeIf(b -> chronione(b.getLocation()));
    }

    @EventHandler
    public void onBlockExplode(BlockExplodeEvent e) {
        e.blockList().removeIf(b -> chronione(b.getLocation()));
    }

    // ---------- portale ----------
    private boolean naSpawnie(Location l) {
        return l.getWorld().equals(swiat("glowny")) && sektor(l) == 0;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPortal(PlayerPortalEvent e) {
        Player p = e.getPlayer();
        // portal powrotny w endzie
        if (e.getFrom().getWorld().equals(swiat("end"))
                && e.getCause() == PlayerTeleportEvent.TeleportCause.END_PORTAL) {
            Location powrot = getConfig().getLocation("cel.powrot");
            if (powrot == null || powrot.getWorld() == null) return;
            e.setCancelled(true);
            getServer().getScheduler().runTask(plugin, () -> p.teleport(powrot));
            return;
        }
        // portal na spawnie netheru (do 20 kratek od celu z /portal nether)
        if (e.getFrom().getWorld().equals(swiat("nether"))
                && e.getCause() == PlayerTeleportEvent.TeleportCause.NETHER_PORTAL) {
            Location spawnNether = getConfig().getLocation("cel.nether");
            Location powrot = getConfig().getLocation("cel.powrotnether");
            if (spawnNether == null || powrot == null || powrot.getWorld() == null) return;
            // portal w obszarze Spawn Nether (config) lub do 20 kratek od celu
            boolean obszar = wObszarze(e.getFrom());
            boolean blisko = e.getFrom().getWorld().equals(spawnNether.getWorld())
                    && e.getFrom().distance(spawnNether) <= 20;
            if (!obszar && !blisko) return; // inne portale normalnie
            e.setCancelled(true);
            getServer().getScheduler().runTask(plugin, () -> p.teleport(powrot));
            return;
        }
        if (!e.getFrom().getWorld().equals(swiat("glowny"))) return;

        String typ;
        if (e.getCause() == PlayerTeleportEvent.TeleportCause.END_PORTAL) typ = "end";
        else if (e.getCause() == PlayerTeleportEvent.TeleportCause.NETHER_PORTAL) typ = "nether";
        else return;

        if (!naSpawnie(e.getFrom())) {
            if (typ.equals("end")) {
                e.setCancelled(true);
                wiadomosc(p, "§cDo endu wejdziesz tylko przez portal na spawnie.");
            }
            return;
        }

        Location cel = getConfig().getLocation("cel." + typ);
        if (cel == null || cel.getWorld() == null) {
            e.setCancelled(true);
            wiadomosc(p, "§cCel portalu nie jest ustawiony (/portal " + typ + ").");
            return;
        }
        e.setCancelled(true);
        getServer().getScheduler().runTask(plugin, () -> p.teleport(cel));
    }

    // pierwsze wyjście z endu (napisy końcowe) idzie przez respawn, nie przez portal
    @EventHandler(priority = EventPriority.HIGH)
    public void onRespawn(PlayerRespawnEvent e) {
        if (e.getRespawnReason() != PlayerRespawnEvent.RespawnReason.END_PORTAL) return;
        Location powrot = getConfig().getLocation("cel.powrot");
        if (powrot != null && powrot.getWorld() != null) e.setRespawnLocation(powrot);
    }

    @EventHandler(ignoreCancelled = true)
    public void onEntityPortal(EntityPortalEvent e) {
        // przedmioty i moby nie przejdą przez portal endu poza spawnem
        if (e.getFrom().getWorld().equals(swiat("glowny")) && !naSpawnie(e.getFrom())
                && e.getTo() != null && e.getTo().getWorld().equals(swiat("end")))
            e.setCancelled(true);
    }

    private void wiadomosc(Player p, String tekst) {
        long teraz = System.currentTimeMillis();
        if (teraz - komunikaty.getOrDefault(p.getUniqueId(), 0L) < 2000) return;
        komunikaty.put(p.getUniqueId(), teraz);
        p.sendMessage(tekst);
    }

    private boolean pasuje(int swiat, int swiatZ, int spawnX, int spawnZ, double x, double z, String co, int rozmiar) {
        if (rozmiar < 32) return false;
        if (!aktywne()) return true;
        if (!co.equals("swiat") && !co.equals("spawn")) return true;
        double luzX = (swiat - spawnX) / 2.0 - Math.abs(x - cx());
        double luzZ = (swiatZ - spawnZ) / 2.0 - Math.abs(z - cz());
        return spawnX >= 60 && spawnZ >= 60 && Math.min(luzX, luzZ) >= 60 * SEKTORY;
    }

    private boolean wObszarze(Location l) {
        double x1 = getConfig().getDouble("spawn_nether.x1"), x2 = getConfig().getDouble("spawn_nether.x2");
        double z1 = getConfig().getDouble("spawn_nether.z1"), z2 = getConfig().getDouble("spawn_nether.z2");
        return l.getX() >= Math.min(x1, x2) && l.getX() <= Math.max(x1, x2)
                && l.getZ() >= Math.min(z1, z2) && l.getZ() <= Math.max(z1, z2);
    }

    // ---------- komendy ----------
    boolean komenda(CommandSender s, Command c, String label, String[] args) {
        if (c.getName().equals("granica")) {
            if (args.length == 2 && args[0].equals("nether") && args[1].equals("auto")) {
                getConfig().set("nether_auto", true);
                saveConfig();
                ustawGranice();
                s.sendMessage("§aGranica netheru dopasowuje się teraz do świata (1/8).");
                return true;
            }
            if (args.length == 1 && args[0].equals("srodek")) {
                if (!(s instanceof Player gracz) || !gracz.getWorld().equals(swiat("glowny"))) {
                    s.sendMessage("§cStań w głównym świecie i wpisz komendę.");
                    return true;
                }
                double staryX = cx(), staryZ = cz();
                getConfig().set("srodek.x", (double) gracz.getLocation().getBlockX());
                getConfig().set("srodek.z", (double) gracz.getLocation().getBlockZ());
                if (!pasuje(getConfig().getInt("rozmiar.swiat"), (int) (polowaZ() * 2),
                        getConfig().getInt("rozmiar.spawn"), getConfig().getInt("rozmiar.spawn_z"),
                        getConfig().getDouble("spawn.x"), getConfig().getDouble("spawn.z"),
                        "swiat", getConfig().getInt("rozmiar.swiat"))) {
                    getConfig().set("srodek.x", staryX);
                    getConfig().set("srodek.z", staryZ);
                    s.sendMessage("§cSektory się tu nie mieszczą. Wpisz /sektor wylacz albo ustaw środek bliżej spawnu.");
                    return true;
                }
                saveConfig();
                ustawGranice();
                s.sendMessage("§aŚrodek świata ustawiony tutaj: X " + (int) cx() + ", Z " + (int) cz());
                return true;
            }
            if (args.length == 3 && args[0].equals("swiat")) {
                int szerX, dlZ;
                try { szerX = Integer.parseInt(args[1]); dlZ = Integer.parseInt(args[2]); }
                catch (NumberFormatException ex) { return false; }
                if (szerX < 100 || dlZ < 100 || !pasuje(szerX, dlZ, getConfig().getInt("rozmiar.spawn"),
                        getConfig().getInt("rozmiar.spawn_z"), getConfig().getDouble("spawn.x"),
                        getConfig().getDouble("spawn.z"), "swiat", szerX)) {
                    s.sendMessage("§cZły rozmiar: min. 100, a z sektorami min. 300 kratek od spawnu do każdej krawędzi.");
                    return true;
                }
                getConfig().set("rozmiar.swiat", szerX);
                getConfig().set("rozmiar.swiat_z", dlZ);
                saveConfig();
                ustawGranice();
                s.sendMessage("§aUstawiono świat: " + szerX + "x" + dlZ + " (X x Z)");
                return true;
            }
            if (args.length != 2 || !List.of("swiat", "spawn", "nether", "end").contains(args[0])) return false;
            int rozmiar;
            try { rozmiar = Integer.parseInt(args[1]); }
            catch (NumberFormatException ex) { return false; }

            boolean sw = args[0].equals("swiat"), sp = args[0].equals("spawn");
            if (!pasuje(sw ? rozmiar : getConfig().getInt("rozmiar.swiat"),
                    sw ? rozmiar : (int) (polowaZ() * 2),
                    sp ? rozmiar : getConfig().getInt("rozmiar.spawn"),
                    sp ? rozmiar : getConfig().getInt("rozmiar.spawn_z"),
                    getConfig().getDouble("spawn.x"), getConfig().getDouble("spawn.z"), args[0], rozmiar)) {
                s.sendMessage("§cZły rozmiar: spawn min. 60, a od spawnu do granicy świata min. 300 kratek z każdej strony.");
                return true;
            }
            if (sp) getConfig().set("rozmiar.spawn_z", rozmiar);
            getConfig().set("rozmiar." + args[0], rozmiar);
            if (sw) getConfig().set("rozmiar.swiat_z", null); // jedna liczba = kwadrat
            if (args[0].equals("nether")) getConfig().set("nether_auto", false); // ręczny rozmiar
            saveConfig();
            ustawGranice();
            s.sendMessage("§aUstawiono " + args[0] + ": " + rozmiar + "x" + rozmiar);
            return true;
        }
        if (c.getName().equals("sektor") && args.length == 1 && (args[0].equals("wylacz") || args[0].equals("wlacz"))) {
            if (!s.hasPermission("bosysektory.admin")) { s.sendMessage("§cBrak uprawnień."); return true; }
            boolean wlacz = args[0].equals("wlacz");
            getConfig().set("sektory_wlaczone", wlacz);
            if (wlacz && !pasuje(getConfig().getInt("rozmiar.swiat"), (int) (polowaZ() * 2), getConfig().getInt("rozmiar.spawn"),
                    getConfig().getInt("rozmiar.spawn_z"), getConfig().getDouble("spawn.x"),
                    getConfig().getDouble("spawn.z"), "swiat", getConfig().getInt("rozmiar.swiat"))) {
                getConfig().set("sektory_wlaczone", false);
                s.sendMessage("§cSektory się nie mieszczą. Powiększ świat albo zmniejsz spawn.");
                return true;
            }
            saveConfig();
            s.sendMessage(wlacz ? "§aSektory włączone." : "§aSektory wyłączone, granice działają dalej.");
            return true;
        }
        if (!(s instanceof Player p)) return true;
        if (c.getName().equals("portal")) {
            if (args.length != 1 || !List.of("end", "nether", "powrot", "powrotnether").contains(args[0])) return false;
            getConfig().set("cel." + args[0], p.getLocation());
            saveConfig();
            p.sendMessage("§aUstawiono cel portalu: " + args[0]);
            return true;
        }
        if ((args.length == 2 || args.length == 3) && args[0].equals("spawn")) {
            if (!p.hasPermission("bosysektory.admin")) { p.sendMessage("§cBrak uprawnień."); return true; }
            if (!p.getWorld().equals(swiat("glowny"))) { p.sendMessage("§cSpawn ustawisz tylko w głównym świecie."); return true; }
            int szer, dl;
            try {
                szer = Integer.parseInt(args[1]);
                dl = args.length == 3 ? Integer.parseInt(args[2]) : szer;
            } catch (NumberFormatException ex) { return false; }
            double x = p.getLocation().getBlockX(), z = p.getLocation().getBlockZ();
            if (!pasuje(getConfig().getInt("rozmiar.swiat"), (int) (polowaZ() * 2), szer, dl, x, z, "spawn", Math.min(szer, dl))) {
                p.sendMessage("§cZły rozmiar lub miejsce: spawn min. 60 i min. 300 kratek od granicy świata.");
                return true;
            }
            getConfig().set("spawn.x", x);
            getConfig().set("spawn.z", z);
            getConfig().set("rozmiar.spawn", szer);
            getConfig().set("rozmiar.spawn_z", dl);
            saveConfig();
            p.sendMessage("§aSektor spawn: " + szer + "x" + dl + " (X x Z) ze środkiem tutaj.");
            return true;
        }
        if (!p.getWorld().equals(swiat("glowny"))) p.sendMessage("§7W tym świecie nie ma sektorów.");
        else p.sendMessage("§dJesteś w: " + nazwa(sektor(p.getLocation())));
        return true;
    }
}
