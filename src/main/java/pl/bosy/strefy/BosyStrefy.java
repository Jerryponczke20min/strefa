package pl.bosy.strefy;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.command.*;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.hanging.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.util.*;

public class BosyStrefy extends JavaPlugin implements Listener {

    enum Flag {
        NISZCZENIE("Niszczenie bloków", Material.IRON_PICKAXE, false),
        STAWIANIE("Stawianie bloków", Material.GRASS_BLOCK, false),
        COBWEBY("Stawianie pajęczyn", Material.COBWEB, false),
        WIADRA("Wiadra (woda, lawa)", Material.BUCKET, false),
        EVENTOWKI("Używanie eventówek", Material.NETHER_STAR, false),
        PERLY("Perły endu", Material.ENDER_PEARL, false),
        PORTALE("Używanie portali", Material.OBSIDIAN, true),
        INTERAKCJA("Drzwi, skrzynie, przyciski", Material.CHEST, true),
        PVP("PvP", Material.IRON_SWORD, false),
        WYBUCHY("Niszczenie przez wybuchy", Material.TNT, false),
        MOBY("Pojawianie się mobów", Material.ZOMBIE_HEAD, false),
        WYRZUCANIE("Wyrzucanie itemów", Material.DROPPER, true);

        final String title; final Material icon; final boolean def;
        Flag(String title, Material icon, boolean def) { this.title = title; this.icon = icon; this.def = def; }
    }

    static class Region {
        String name, world;
        int x1, y1, z1, x2, y2, z2;
        int weather = 0, time = 0; // 0 = jak na serwerze
        final EnumMap<Flag, Boolean> flags = new EnumMap<>(Flag.class);

        int cell = 0; // 0 = zwykly prostokat
        final Set<String> removed = new HashSet<>(); // wyciete kwadraty "i,j"

        boolean cut(int x, int z) {
            return cell > 0 && removed.contains((x - x1) / cell + "," + (z - z1) / cell);
        }

        final List<int[]> points = new ArrayList<>(); // rogi wielokata {x, z}

        boolean inShape(int x, int z) {
            if (points.size() < 3) return true;
            boolean in = false;
            for (int i = 0, j = points.size() - 1; i < points.size(); j = i++) {
                int[] a = points.get(i), b = points.get(j);
                double dx = b[0] - a[0], dz = b[1] - a[1], len = dx * dx + dz * dz;
                double t = len == 0 ? 0 : Math.max(0, Math.min(1, ((x - a[0]) * dx + (z - a[1]) * dz) / len));
                if (Math.hypot(a[0] + t * dx - x, a[1] + t * dz - z) <= 0.71) return true; // blok na krawedzi
                if ((a[1] > z) != (b[1] > z) && x < dx * (z - a[1]) / dz + a[0]) in = !in;
            }
            return in;
        }

        boolean contains(Location l) {
            return l.getWorld().getName().equals(world)
                    && l.getBlockX() >= x1 && l.getBlockX() <= x2
                    && l.getBlockY() >= y1 && l.getBlockY() <= y2
                    && l.getBlockZ() >= z1 && l.getBlockZ() <= z2
                    && !cut(l.getBlockX(), l.getBlockZ())
                    && inShape(l.getBlockX(), l.getBlockZ());
        }
        long volume() { return (long) (x2 - x1 + 1) * (y2 - y1 + 1) * (z2 - z1 + 1); }
    }

    static class Menu implements InventoryHolder {
        final Region region; Inventory inv;
        Menu(Region r) { region = r; }
        @Override public Inventory getInventory() { return inv; }
    }

    private static final String[] WEATHER = {"Jak na serwerze", "Słońce", "Deszcz"};
    private static final String[] TIMES = {"Jak na serwerze", "Rano", "Południe", "Zachód słońca", "Noc"};
    private static final long[] TICKS = {0, 1000, 6000, 12500, 18000};
    private final Set<UUID> changedSky = new HashSet<>();

    private final Map<String, Region> regions = new LinkedHashMap<>();
    private final Map<UUID, Location> pos1 = new HashMap<>(), pos2 = new HashMap<>();
    private final Set<UUID> bypass = new HashSet<>();
    private List<String> eventItems = new ArrayList<>();
    private NamespacedKey wandKey;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        importujStareSektory();
        sektory = new Sektory(this);
        sektory.start();
        wandKey = new NamespacedKey(this, "rozdzka");
        load();
        getServer().getPluginManager().registerEvents(this, this);
        Bukkit.getScheduler().runTaskTimer(this, () -> Bukkit.getOnlinePlayers().forEach(this::sky), 10, 10);
        Bukkit.getScheduler().runTaskTimer(this, this::showShapes, 10, 5);
    }

    private Sektory sektory;

    @Override
    public void onDisable() {
        if (sektory != null) sektory.stop();
    }

    /** Jednorazowo przenosi ustawienia ze starego pluginu BosySektory. */
    private void importujStareSektory() {
        File file = new File(getDataFolder().getParentFile(), "BosySektory/config.yml");
        if (!file.exists() || getConfig().getBoolean("zaimportowano", false)) return;
        YamlConfiguration stary = YamlConfiguration.loadConfiguration(file);
        for (String klucz : new String[]{"srodek", "swiaty", "rozmiar", "cel", "spawn", "spawn_nether", "nether_auto"})
            if (stary.contains(klucz)) getConfig().set(klucz, stary.get(klucz));
        getConfig().set("zaimportowano", true);
        saveConfig();
    }

    private void load() {
        eventItems = new ArrayList<>(getConfig().getStringList("eventowki"));
        ConfigurationSection all = getConfig().getConfigurationSection("strefy");
        if (all == null) return;
        for (String name : all.getKeys(false)) {
            ConfigurationSection s = all.getConfigurationSection(name);
            // stare sektory: usuwamy ich bariery i nie wczytujemy
            if (s.getBoolean("sektor")) { removeBarriers(s); continue; }
            Region r = new Region();
            r.name = name; r.world = s.getString("world");
            r.x1 = s.getInt("x1"); r.y1 = s.getInt("y1"); r.z1 = s.getInt("z1");
            r.x2 = s.getInt("x2"); r.y2 = s.getInt("y2"); r.z2 = s.getInt("z2");
            for (Flag f : Flag.values()) r.flags.put(f, s.getBoolean("flagi." + f.name(), f.def));
            r.weather = Math.floorMod(s.getInt("pogoda"), WEATHER.length);
            r.time = Math.floorMod(s.getInt("pora"), TIMES.length);
            r.cell = s.getInt("kratka");
            r.removed.addAll(s.getStringList("wyciete"));
            for (String point : s.getStringList("rogi")) {
                String[] t = point.split(",");
                r.points.add(new int[]{Integer.parseInt(t[0]), Integer.parseInt(t[1])});
            }
            regions.put(name, r);
        }
    }

    private void removeBarriers(ConfigurationSection s) {
        World w = Bukkit.getWorld(s.getString("world", ""));
        if (w == null) return;
        for (String pos : s.getStringList("bloki")) {
            String[] t = pos.split(",");
            Block b = w.getBlockAt(Integer.parseInt(t[0]), Integer.parseInt(t[1]), Integer.parseInt(t[2]));
            if (b.getType() == Material.BARRIER) b.setType(Material.AIR, false);
        }
    }

    private void save() {
        getConfig().set("strefy", null);
        for (Region r : regions.values()) {
            String p = "strefy." + r.name + ".";
            getConfig().set(p + "world", r.world);
            getConfig().set(p + "x1", r.x1); getConfig().set(p + "y1", r.y1); getConfig().set(p + "z1", r.z1);
            getConfig().set(p + "x2", r.x2); getConfig().set(p + "y2", r.y2); getConfig().set(p + "z2", r.z2);
            getConfig().set(p + "pogoda", r.weather);
            getConfig().set(p + "pora", r.time);
            getConfig().set(p + "kratka", r.cell);
            getConfig().set(p + "wyciete", new ArrayList<>(r.removed));
            getConfig().set(p + "rogi", r.points.stream().map(t -> t[0] + "," + t[1]).toList());
            r.flags.forEach((f, v) -> getConfig().set(p + "flagi." + f.name(), v));
        }
        getConfig().set("eventowki", eventItems);
        saveConfig();
    }

    // przy nakladajacych sie strefach wygrywa najmniejsza
    private Region at(Location l) {
        Region best = null;
        for (Region r : regions.values())
            if (r.contains(l) && (best == null || r.volume() < best.volume())) best = r;
        return best;
    }

    private boolean denied(Location l, Flag f) {
        Region r = at(l);
        return r != null && !r.flags.get(f);
    }

    private boolean blocked(Player p, Location l, Flag f) {
        if (p != null && f != Flag.PVP && bypasses(p)) return false;
        if (!denied(l, f)) return false;
        if (p != null) p.sendActionBar(text("&cTego nie można tu robić: " + f.title));
        return true;
    }

    private static Component text(String s) {
        return LegacyComponentSerializer.legacyAmpersand().deserialize(s).decoration(TextDecoration.ITALIC, false);
    }
    private void msg(CommandSender s, String m) { s.sendMessage(text("&8[&dStrefy&8] &7" + m)); }

    private static String itemId(ItemStack i) {
        if (i == null || i.getType().isAir()) return "";
        ItemMeta m = i.getItemMeta();
        String name = m != null && m.hasDisplayName()
                ? PlainTextComponentSerializer.plainText().serialize(m.displayName()) : "";
        return i.getType().name() + "|" + name;
    }
    private boolean isEvent(ItemStack i) { return eventItems.contains(itemId(i)); }

    // pogoda i pora widziane tylko przez graczy w strefie
    private void sky(Player p) {
        Region r = at(p.getLocation());
        if (r == null || (r.weather == 0 && r.time == 0)) {
            if (changedSky.remove(p.getUniqueId())) { p.resetPlayerWeather(); p.resetPlayerTime(); }
            return;
        }
        changedSky.add(p.getUniqueId());
        if (r.weather == 0) p.resetPlayerWeather();
        else p.setPlayerWeather(r.weather == 1 ? WeatherType.CLEAR : WeatherType.DOWNFALL);
        if (r.time == 0) p.resetPlayerTime();
        else p.setPlayerTime(TICKS[r.time], false);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) { changedSky.remove(e.getPlayer().getUniqueId()); }

    private ItemStack option(Material mat, String title, String value) {
        ItemStack i = new ItemStack(mat);
        ItemMeta meta = i.getItemMeta();
        meta.displayName(text("&b" + title));
        meta.lore(List.of(text("&7Teraz: &f" + value), text("&7Kliknij, aby zmienić")));
        i.setItemMeta(meta);
        return i;
    }

    // ---------- rangi z BosyBoard ----------
    private YamlConfiguration ranks = new YamlConfiguration();
    private long ranksModified = -1;

    private boolean staff(Player p) {
        File file = new File(getDataFolder().getParentFile(), "BosyBoard/data.yml");
        if (!file.exists()) return false;
        if (file.lastModified() != ranksModified) { // czytaj tylko po zmianie
            ranksModified = file.lastModified();
            ranks = YamlConfiguration.loadConfiguration(file);
        }
        String rank = clean(ranks.getString(p.getUniqueId() + ".ranga", ""));
        List<String> list = getConfig().contains("rangi") ? getConfig().getStringList("rangi")
                : List.of("Właściciel", "Współwłaściciel", "Administrator", "Admin", "Technik",
                        "Owner", "CoOwner", "COwner");
        return !rank.isEmpty() && list.stream().anyMatch(x -> clean(x).equals(rank));
    }

    /** Usuwa kolory, spacje, myslniki i ozdobniki; zamienia male kapitaliki. */
    private static String clean(String s) {
        s = s.replaceAll("(?i)[&§]#[0-9a-f]{6}|<[^>]*>|[&§][0-9a-fk-orx]", "").toLowerCase(Locale.ROOT);
        s = plain(s);
        String small = "ᴀʙᴄᴅᴇꜰɢʜɪᴊᴋʟᴍɴᴏᴘʀꜱᴛᴜᴠᴡʏᴢ", normal = "abcdefghijklmnoprstuvwyz";
        for (int i = 0; i < small.length(); i++) s = s.replace(small.charAt(i), normal.charAt(i));
        return s.replaceAll("[^a-z]", "");
    }

    /** Zamienia polskie litery na zwykle. */
    private static String plain(String s) {
        String from = "ąćęłńóśźż", to = "acelnoszz";
        for (int i = 0; i < from.length(); i++) s = s.replace(from.charAt(i), to.charAt(i));
        return s;
    }

    private boolean allowed(Player p) { return p.hasPermission("strefy.admin") || staff(p); }

    // ranga omija strefy od razu, OP bez rangi dopiero po /strefa bypass
    private boolean bypasses(Player p) {
        boolean toggled = bypass.contains(p.getUniqueId());
        return staff(p) != toggled && allowed(p);
    }

    // ---------- komendy ----------
    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        if (List.of("granica", "portal", "sektor").contains(c.getName())) return sektory.komenda(s, c, label, a);
        if (!(s instanceof Player p)) { msg(s, "Tylko dla graczy."); return true; }
        if (!allowed(p)) { msg(p, "&cTylko dla: Właściciel, Współwłaściciel, Administrator, Technik."); return true; }
        String sub = a.length > 0 ? plain(a[0].toLowerCase(Locale.ROOT)) : "";
        if (sub.equals("opcje")) sub = "gui";
        if (sub.equals("omijanie")) sub = "bypass";
        UUID id = p.getUniqueId();
        switch (sub) {
            case "rozdzka" -> {
                ItemStack w = new ItemStack(Material.BLAZE_ROD);
                ItemMeta m = w.getItemMeta();
                m.displayName(text("&dRóżdżka stref"));
                m.getPersistentDataContainer().set(wandKey, org.bukkit.persistence.PersistentDataType.BYTE, (byte) 1);
                w.setItemMeta(m);
                p.getInventory().addItem(w);
                msg(p, "Prawy na blok = dodaj rog, lewy = cofnij ostatni, kucanie + lewy = od nowa.");
            }
            case "pos1" -> setPos(p, pos1, p.getLocation(), 1);
            case "pos2" -> setPos(p, pos2, p.getLocation(), 2);
            case "stworz" -> {
                if (a.length < 2 || !a[1].matches("[A-Za-z0-9_-]+")) { msg(p, "/" + label + " stworz <nazwa> (bez polskich znaków)"); return true; }
                String name = a[1].toLowerCase(Locale.ROOT);
                if (regions.containsKey(name)) { msg(p, "Ta nazwa jest zajęta."); return true; }
                if (a.length > 2 && plain(a[2].toLowerCase(Locale.ROOT)).equals("dokladna")) {
                    if (pos1.get(id) == null || pos2.get(id) == null) { msg(p, "Użyj /strefa pos1 i pos2."); return true; }
                    create(p, name, pos1.get(id), pos2.get(id), true);
                    return true;
                }
                List<Location> corners = points.get(id);
                if (corners != null && !corners.isEmpty()) {
                    if (corners.size() < 3) { msg(p, "Zaznacz co najmniej 3 rogi."); return true; }
                    if (a.length < 3 || !a[2].matches("[0-9]{1,3}") || (a.length > 3 && !a[3].matches("[0-9]{1,3}"))) {
                        msg(p, "/strefa stworz <nazwa> <w gore> [w dol], np. /strefa stworz spawn 50 5");
                        return true;
                    }
                    createShape(p, name, corners, Integer.parseInt(a[2]), a.length > 3 ? Integer.parseInt(a[3]) : 0);
                    return true;
                }
                Location l1 = pos1.get(id), l2 = pos2.get(id);
                if (l1 == null || l2 == null || !l1.getWorld().equals(l2.getWorld())) { msg(p, "Zaznacz rogi różdżką."); return true; }
                create(p, name, l1, l2, false);
            }
            case "gui", "usun" -> {
                Region r = a.length > 1 ? regions.get(a[1].toLowerCase(Locale.ROOT)) : at(p.getLocation());
                if (r == null) { msg(p, "Nie ma takiej strefy."); return true; }
                if (sub.equals("gui")) openMenu(p, r);
                else if (a.length < 2) msg(p, "Podaj nazwę: /strefa usun <nazwa>");
                else { regions.remove(r.name); save(); msg(p, "Usunięto strefę " + r.name + "."); }
            }
            case "lista" -> msg(p, regions.isEmpty() ? "Brak stref." : String.join(", ", regions.keySet()));
            case "eventowka" -> {
                String item = itemId(p.getInventory().getItemInMainHand());
                if (item.isEmpty()) { msg(p, "Weź eventówkę do ręki."); return true; }
                if (eventItems.remove(item)) msg(p, "Usunięto z eventówek.");
                else { eventItems.add(item); msg(p, "Dodano do eventówek."); }
                save();
            }
            case "bypass" -> {
                if (!bypass.remove(id)) bypass.add(id);
                msg(p, "Omijanie stref: " + (bypasses(p) ? "włączone" : "wyłączone"));
            }
            default -> {
                msg(p, "&dKomendy stref:");
                for (String line : new String[]{
                        "/strefa różdżka &7- zaznaczanie rogów", "/strefa pos1, pos2 &7- pozycja, w której stoisz",
                        "/strefa stwórz <nazwa> <góra> [dół] &7- nowa strefa", "/strefa opcje [nazwa] &7- ustawienia",
                        "/strefa usuń <nazwa>", "/strefa lista", "/strefa eventówka &7- przedmiot z ręki",
                        "/strefa omijanie &7- włącz lub wyłącz omijanie blokad"})
                    p.sendMessage(text("&d" + line));
            }
        }
        return true;
    }

    private void setPos(Player p, Map<UUID, Location> map, Location l, int nr) {
        map.put(p.getUniqueId(), l);
        msg(p, "Pozycja " + nr + ": " + l.getBlockX() + " " + l.getBlockY() + " " + l.getBlockZ());
    }

    // ---------- zaznaczanie rogów ----------
    private final Map<UUID, List<Location>> points = new HashMap<>();

    private boolean isWand(ItemStack item) {
        return item != null && item.hasItemMeta() && item.getItemMeta().getPersistentDataContainer().has(wandKey);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onWand(PlayerInteractEvent e) {
        Player p = e.getPlayer();
        if (e.getAction() == Action.PHYSICAL || !isWand(e.getItem()) || !allowed(p)) return;
        e.setCancelled(true);
        if (e.getHand() != EquipmentSlot.HAND) return;
        List<Location> list = points.computeIfAbsent(p.getUniqueId(), k -> new ArrayList<>());
        if (e.getAction() == Action.LEFT_CLICK_BLOCK || e.getAction() == Action.LEFT_CLICK_AIR) {
            if (p.isSneaking()) list.clear();
            else if (!list.isEmpty()) list.remove(list.size() - 1);
            msg(p, "Rogów: " + list.size());
            return;
        }
        Block b = e.getClickedBlock();
        if (b == null) return;
        if (!list.isEmpty() && !list.get(0).getWorld().equals(b.getWorld())) list.clear();
        list.add(b.getLocation());
        msg(p, "Róg " + list.size() + ": " + b.getX() + " " + b.getY() + " " + b.getZ());
    }

    private void showShapes() {
        Particle.DustOptions blue = new Particle.DustOptions(Color.AQUA, 1.3f);
        for (Player p : Bukkit.getOnlinePlayers()) {
            List<Location> list = points.get(p.getUniqueId());
            if (list == null || list.isEmpty() || !list.get(0).getWorld().equals(p.getWorld())
                    || !isWand(p.getInventory().getItemInMainHand())) continue;
            Location me = p.getLocation();
            for (int i = 0; i < list.size(); i++) {
                Location a = list.get(i), b = list.get((i + 1) % list.size());
                double dx = b.getX() - a.getX(), dz = b.getZ() - a.getZ();
                int steps = (int) Math.ceil(Math.hypot(dx, dz) * 2);
                for (int n = 0; n <= steps; n++) {
                    double t = steps == 0 ? 0 : (double) n / steps;
                    double x = a.getX() + dx * t + 0.5, z = a.getZ() + dz * t + 0.5;
                    if (Math.abs(x - me.getX()) > 40 || Math.abs(z - me.getZ()) > 40) continue;
                    p.spawnParticle(Particle.DUST, x, me.getY() + 0.2, z, 1, 0, 0, 0, 0, blue);
                }
            }
        }
    }

    private void createShape(Player p, String name, List<Location> corners, int up, int down) {
        World w = corners.get(0).getWorld();
        Region r = new Region();
        r.name = name; r.world = w.getName();
        r.x1 = corners.stream().mapToInt(Location::getBlockX).min().getAsInt();
        r.x2 = corners.stream().mapToInt(Location::getBlockX).max().getAsInt();
        r.z1 = corners.stream().mapToInt(Location::getBlockZ).min().getAsInt();
        r.z2 = corners.stream().mapToInt(Location::getBlockZ).max().getAsInt();
        int base = corners.stream().mapToInt(Location::getBlockY).min().getAsInt();
        r.y1 = Math.max(w.getMinHeight(), base - down);
        r.y2 = Math.min(w.getMaxHeight(), base + up);
        for (Location c : corners) r.points.add(new int[]{c.getBlockX(), c.getBlockZ()});
        for (Flag f : Flag.values()) r.flags.put(f, f.def);
        regions.put(name, r); save();
        points.remove(p.getUniqueId());
        msg(p, "Strefa " + name + " od Y " + r.y1 + " do Y " + r.y2 + ".");
        openMenu(p, r);
    }

    private void create(Player p, String name, Location l1, Location l2, boolean exact) {
        Region r = new Region();
        r.name = name; r.world = l1.getWorld().getName();
        r.x1 = Math.min(l1.getBlockX(), l2.getBlockX()); r.x2 = Math.max(l1.getBlockX(), l2.getBlockX());
        r.z1 = Math.min(l1.getBlockZ(), l2.getBlockZ()); r.z2 = Math.max(l1.getBlockZ(), l2.getBlockZ());
        r.y1 = exact ? Math.min(l1.getBlockY(), l2.getBlockY()) : l1.getWorld().getMinHeight();
        r.y2 = exact ? Math.max(l1.getBlockY(), l2.getBlockY()) : l1.getWorld().getMaxHeight();
        for (Flag f : Flag.values()) r.flags.put(f, f.def);
        regions.put(name, r); save(); openMenu(p, r);
    }

    // ---------- GUI ----------
    private void openMenu(Player p, Region r) {
        Menu m = new Menu(r);
        m.inv = Bukkit.createInventory(m, 18, text("&8Strefa: " + r.name));
        fill(m);
        p.openInventory(m.inv);
    }

    private void fill(Menu m) {
        for (Flag f : Flag.values()) {
            boolean on = m.region.flags.get(f);
            ItemStack i = new ItemStack(f.icon);
            ItemMeta meta = i.getItemMeta();
            meta.displayName(text((on ? "&a" : "&c") + f.title));
            meta.lore(List.of(text(on ? "&aWŁĄCZONE (dozwolone)" : "&cWYŁĄCZONE (zablokowane)"), text("&7Kliknij, aby zmienić")));
            meta.setEnchantmentGlintOverride(on);
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
            i.setItemMeta(meta);
            m.inv.setItem(f.ordinal(), i);
        }
        m.inv.setItem(15, option(Material.SUNFLOWER, "Pogoda", WEATHER[m.region.weather]));
        m.inv.setItem(16, option(Material.CLOCK, "Pora dnia", TIMES[m.region.time]));
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof Menu m)) return;
        e.setCancelled(true);
        int slot = e.getRawSlot();
        if (!(e.getWhoClicked() instanceof Player w && allowed(w))) return;
        if (slot == 15 || slot == 16) {
            if (slot == 15) m.region.weather = (m.region.weather + 1) % WEATHER.length;
            else m.region.time = (m.region.time + 1) % TIMES.length;
            save(); fill(m);
            return;
        }
        if (slot < 0 || slot >= Flag.values().length) return;
        Flag f = Flag.values()[slot];
        m.region.flags.put(f, !m.region.flags.get(f));
        save(); fill(m);
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        InventoryHolder h = e.getView().getTopInventory().getHolder();
        if (h instanceof Menu) e.setCancelled(true);
    }

    // ---------- zabezpieczenia ----------
    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteract(PlayerInteractEvent e) {
        Player p = e.getPlayer();
        ItemStack item = e.getItem();
        Block b = e.getClickedBlock();
        if (isWand(item) && allowed(p)) return; // obsluguje onWand
        if (e.getAction() == Action.PHYSICAL) {
            if (b != null && b.getType() == Material.FARMLAND && blocked(p, b.getLocation(), Flag.NISZCZENIE)) e.setCancelled(true);
            return;
        }
        Location l = b != null ? b.getLocation() : p.getLocation();
        if (item != null && isEvent(item) && (blocked(p, l, Flag.EVENTOWKI) || blocked(p, p.getLocation(), Flag.EVENTOWKI))) {
            e.setCancelled(true); return;
        }
        if (item != null && item.getType() == Material.ENDER_PEARL && e.getAction().isRightClick()
                && blocked(p, p.getLocation(), Flag.PERLY)) { e.setCancelled(true); return; }
        if (b != null && e.getAction() == Action.RIGHT_CLICK_BLOCK && usable(b) && blocked(p, l, Flag.INTERAKCJA))
            e.setUseInteractedBlock(Event.Result.DENY);
    }

    private boolean usable(Block b) {
        Material m = b.getType();
        return b.getState() instanceof InventoryHolder || Tag.DOORS.isTagged(m) || Tag.TRAPDOORS.isTagged(m)
                || Tag.FENCE_GATES.isTagged(m) || Tag.BUTTONS.isTagged(m) || Tag.ANVIL.isTagged(m)
                || m == Material.LEVER || m == Material.ENDER_CHEST;
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        if (blocked(e.getPlayer(), e.getBlock().getLocation(), Flag.NISZCZENIE)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        Flag f = e.getBlockPlaced().getType() == Material.COBWEB ? Flag.COBWEBY : Flag.STAWIANIE;
        if (isEvent(e.getItemInHand()) && blocked(e.getPlayer(), e.getBlock().getLocation(), Flag.EVENTOWKI)) e.setCancelled(true);
        else if (blocked(e.getPlayer(), e.getBlock().getLocation(), f)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onEmpty(PlayerBucketEmptyEvent e) {
        if (blocked(e.getPlayer(), e.getBlock().getLocation(), Flag.WIADRA)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onFill(PlayerBucketFillEvent e) {
        if (blocked(e.getPlayer(), e.getBlock().getLocation(), Flag.WIADRA)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onConsume(PlayerItemConsumeEvent e) {
        if (isEvent(e.getItem()) && blocked(e.getPlayer(), e.getPlayer().getLocation(), Flag.EVENTOWKI)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPortal(PlayerPortalEvent e) {
        if (spawnNetherPortal(e)) return;
        if (blocked(e.getPlayer(), e.getFrom(), Flag.PORTALE)) e.setCancelled(true);
    }

    /** Portal netheru w strefie "spawnnether" przenosi do celu /portal powrotnether */
    private boolean spawnNetherPortal(PlayerPortalEvent e) {
        Location from = e.getFrom();
        if (e.getCause() != PlayerTeleportEvent.TeleportCause.NETHER_PORTAL
                || from.getWorld().getEnvironment() != World.Environment.NETHER) return false;
        boolean inZone = regions.values().stream().anyMatch(r -> r.contains(from)
                && r.name.replaceAll("[_-]", "").equals("spawnnether"));
        if (!inZone) return false;
        e.setCancelled(true);
        Player p = e.getPlayer();
        Location cel = getConfig().getLocation("cel.powrotnether");
        if (cel == null || cel.getWorld() == null) {
            p.sendActionBar(text("&cCel portalu nie jest ustawiony (/portal powrotnether)."));
            return true;
        }
        Bukkit.getScheduler().runTask(this, () -> p.teleport(cel));
        return true;
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPearl(PlayerTeleportEvent e) {
        if (e.getCause() == PlayerTeleportEvent.TeleportCause.ENDER_PEARL
                && blocked(e.getPlayer(), e.getTo(), Flag.PERLY)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent e) {
        if (blocked(e.getPlayer(), e.getPlayer().getLocation(), Flag.WYRZUCANIE)) e.setCancelled(true);
    }

    private Player attacker(Entity damager) {
        if (damager instanceof Player p) return p;
        if (damager instanceof Projectile pr && pr.getShooter() instanceof Player p) return p;
        return null;
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent e) {
        Player p = attacker(e.getDamager());
        Entity v = e.getEntity();
        if (v instanceof ItemFrame || v instanceof ArmorStand) {
            if (blocked(p, v.getLocation(), Flag.NISZCZENIE)) e.setCancelled(true);
            return;
        }
        if (p == null) return;
        if (e.getDamager() == p && isEvent(p.getInventory().getItemInMainHand())
                && blocked(p, v.getLocation(), Flag.EVENTOWKI)) e.setCancelled(true);
        else if (v instanceof Player && v != p
                && (blocked(p, v.getLocation(), Flag.PVP) || blocked(p, p.getLocation(), Flag.PVP))) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onHangingBreak(HangingBreakByEntityEvent e) {
        if (blocked(attacker(e.getRemover()), e.getEntity().getLocation(), Flag.NISZCZENIE)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onHangingPlace(HangingPlaceEvent e) {
        if (blocked(e.getPlayer(), e.getEntity().getLocation(), Flag.STAWIANIE)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onFrame(PlayerInteractEntityEvent e) {
        if (e.getRightClicked() instanceof ItemFrame f && blocked(e.getPlayer(), f.getLocation(), Flag.INTERAKCJA))
            e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onStand(PlayerArmorStandManipulateEvent e) {
        if (blocked(e.getPlayer(), e.getRightClicked().getLocation(), Flag.INTERAKCJA)) e.setCancelled(true);
    }

    @EventHandler
    public void onExplode(EntityExplodeEvent e) {
        e.blockList().removeIf(b -> denied(b.getLocation(), Flag.WYBUCHY));
    }

    @EventHandler
    public void onBlockExplode(BlockExplodeEvent e) {
        e.blockList().removeIf(b -> denied(b.getLocation(), Flag.WYBUCHY));
    }

    @EventHandler(ignoreCancelled = true)
    public void onSpawn(CreatureSpawnEvent e) {
        var reason = e.getSpawnReason();
        if (e.getEntity() instanceof Mob && reason != CreatureSpawnEvent.SpawnReason.CUSTOM
                && reason != CreatureSpawnEvent.SpawnReason.COMMAND
                && reason != CreatureSpawnEvent.SpawnReason.SPAWNER_EGG && denied(e.getLocation(), Flag.MOBY))
            e.setCancelled(true);
    }

    // woda/lawa i tloki z zewnatrz nie moga wejsc do strefy
    @EventHandler(ignoreCancelled = true)
    public void onFlow(BlockFromToEvent e) {
        Region to = at(e.getToBlock().getLocation());
        if (to != null && to != at(e.getBlock().getLocation()) && !to.flags.get(Flag.WIADRA)) e.setCancelled(true);
    }

    private boolean pistonBlocked(Block piston, List<Block> moved, BlockFace dir) {
        Region own = at(piston.getLocation());
        List<Block> check = new ArrayList<>(moved);
        for (Block b : moved) check.add(b.getRelative(dir));
        check.add(piston.getRelative(dir));
        for (Block b : check) {
            Region r = at(b.getLocation());
            if (r != null && r != own && !r.flags.get(Flag.STAWIANIE)) return true;
        }
        return false;
    }

    @EventHandler(ignoreCancelled = true)
    public void onExtend(BlockPistonExtendEvent e) {
        if (pistonBlocked(e.getBlock(), e.getBlocks(), e.getDirection())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onRetract(BlockPistonRetractEvent e) {
        if (pistonBlocked(e.getBlock(), e.getBlocks(), e.getDirection())) e.setCancelled(true);
    }
}
