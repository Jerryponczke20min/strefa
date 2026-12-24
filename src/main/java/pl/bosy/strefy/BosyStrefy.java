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
        boolean sector, wall;
        int wallY;
        List<String> placed = new ArrayList<>(); // bariery postawione przez plugin
        final EnumMap<Flag, Boolean> flags = new EnumMap<>(Flag.class);

        boolean contains(Location l) {
            return l.getWorld().getName().equals(world)
                    && l.getBlockX() >= x1 && l.getBlockX() <= x2
                    && l.getBlockY() >= y1 && l.getBlockY() <= y2
                    && l.getBlockZ() >= z1 && l.getBlockZ() <= z2;
        }
        long volume() { return (long) (x2 - x1 + 1) * (y2 - y1 + 1) * (z2 - z1 + 1); }
    }

    static class ListMenu implements InventoryHolder {
        Inventory inv; final List<String> names = new ArrayList<>();
        @Override public Inventory getInventory() { return inv; }
    }

    static class SizeMenu implements InventoryHolder {
        Inventory inv; int width = 50, length = 50;
        @Override public Inventory getInventory() { return inv; }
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
        wandKey = new NamespacedKey(this, "rozdzka");
        load();
        getServer().getPluginManager().registerEvents(this, this);
        Bukkit.getScheduler().runTaskTimer(this, () -> Bukkit.getOnlinePlayers().forEach(this::sky), 10, 10);
        Bukkit.getScheduler().runTaskTimer(this, () -> Bukkit.getOnlinePlayers().forEach(this::showWalls), 40, 70);
    }

    private void load() {
        eventItems = new ArrayList<>(getConfig().getStringList("eventowki"));
        ConfigurationSection all = getConfig().getConfigurationSection("strefy");
        if (all == null) return;
        for (String name : all.getKeys(false)) {
            ConfigurationSection s = all.getConfigurationSection(name);
            Region r = new Region();
            r.name = name; r.world = s.getString("world");
            r.x1 = s.getInt("x1"); r.y1 = s.getInt("y1"); r.z1 = s.getInt("z1");
            r.x2 = s.getInt("x2"); r.y2 = s.getInt("y2"); r.z2 = s.getInt("z2");
            for (Flag f : Flag.values()) r.flags.put(f, s.getBoolean("flagi." + f.name(), f.def));
            r.weather = Math.floorMod(s.getInt("pogoda"), WEATHER.length);
            r.time = Math.floorMod(s.getInt("pora"), TIMES.length);
            r.sector = s.getBoolean("sektor");
            r.wall = s.getBoolean("sciana");
            r.wallY = s.getInt("scianaY");
            r.placed = new ArrayList<>(s.getStringList("bloki"));
            regions.put(name, r);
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
            getConfig().set(p + "sektor", r.sector);
            getConfig().set(p + "sciana", r.wall);
            getConfig().set(p + "scianaY", r.wallY);
            getConfig().set(p + "bloki", r.placed);
            getConfig().set(p + "pora", r.time);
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
        if (!(s instanceof Player p)) { msg(s, "Tylko dla graczy."); return true; }
        if (!allowed(p)) { msg(p, "&cTylko dla: Właściciel, Współwłaściciel, Administrator, Technik."); return true; }
        String sub = a.length > 0 ? plain(a[0].toLowerCase(Locale.ROOT)) : "";
        if (sub.equals("opcje")) sub = "gui";
        if (sub.equals("omijanie")) sub = "bypass";
        UUID id = p.getUniqueId();
        if (c.getName().equalsIgnoreCase("sektor") && sub.isEmpty()) { openList(p); return true; }
        switch (sub) {
            case "rozdzka" -> {
                ItemStack w = new ItemStack(Material.BLAZE_ROD);
                ItemMeta m = w.getItemMeta();
                m.displayName(text("&dRóżdżka stref"));
                m.getPersistentDataContainer().set(wandKey, org.bukkit.persistence.PersistentDataType.BYTE, (byte) 1);
                w.setItemMeta(m);
                p.getInventory().addItem(w);
                msg(p, "Lewy przycisk myszy: pozycja 1, prawy: pozycja 2.");
            }
            case "pos1" -> setPos(p, pos1, p.getLocation(), 1);
            case "pos2" -> setPos(p, pos2, p.getLocation(), 2);
            case "stworz" -> {
                if (a.length < 2 || !a[1].matches("[A-Za-z0-9_-]+")) { msg(p, "/" + label + " stworz <nazwa> (bez polskich znaków)"); return true; }
                String name = a[1].toLowerCase(Locale.ROOT);
                if (regions.containsKey(name)) { msg(p, "Ta nazwa jest zajęta."); return true; }
                Location l1 = pos1.get(id), l2 = pos2.get(id);
                if (l1 == null || l2 == null || !l1.getWorld().equals(l2.getWorld())) { msg(p, "Zaznacz obie pozycje w jednym świecie."); return true; }
                boolean sector = c.getName().equalsIgnoreCase("sektor");
                if (sector && (Math.abs(l1.getBlockX() - l2.getBlockX()) >= 300 || Math.abs(l1.getBlockZ() - l2.getBlockZ()) >= 300)) {
                    msg(p, "Sektor może mieć najwyżej 300x300."); return true;
                }
                create(p, name, l1, l2, !sector && a.length > 2 && a[2].equalsIgnoreCase("dokladna"), sector);
            }
            case "gui", "usun" -> {
                Region r = a.length > 1 ? regions.get(a[1].toLowerCase(Locale.ROOT)) : at(p.getLocation());
                if (r == null) { msg(p, "Nie ma takiej strefy."); return true; }
                if (sub.equals("gui")) openMenu(p, r);
                else if (a.length < 2) msg(p, "Podaj nazwę: /strefa usun <nazwa>");
                else { removeWall(r); regions.remove(r.name); save(); msg(p, "Usunięto strefę " + r.name + "."); }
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
                        "/strefa stwórz <nazwa> &7- nowa strefa", "/strefa opcje [nazwa] &7- ustawienia",
                        "/strefa usuń <nazwa>", "/strefa lista", "/strefa eventówka &7- przedmiot z ręki",
                        "/strefa omijanie &7- włącz lub wyłącz omijanie blokad", "/sektor &7- menu sektorów"})
                    p.sendMessage(text("&d" + line));
            }
        }
        return true;
    }

    private void setPos(Player p, Map<UUID, Location> map, Location l, int nr) {
        map.put(p.getUniqueId(), l);
        msg(p, "Pozycja " + nr + ": " + l.getBlockX() + " " + l.getBlockY() + " " + l.getBlockZ());
    }

    private void create(Player p, String name, Location l1, Location l2, boolean exact, boolean sector) {
        Region r = new Region();
        r.name = name; r.world = l1.getWorld().getName();
        r.x1 = Math.min(l1.getBlockX(), l2.getBlockX()); r.x2 = Math.max(l1.getBlockX(), l2.getBlockX());
        r.z1 = Math.min(l1.getBlockZ(), l2.getBlockZ()); r.z2 = Math.max(l1.getBlockZ(), l2.getBlockZ());
        r.y1 = exact ? Math.min(l1.getBlockY(), l2.getBlockY()) : l1.getWorld().getMinHeight();
        r.y2 = exact ? Math.max(l1.getBlockY(), l2.getBlockY()) : l1.getWorld().getMaxHeight();
        for (Flag f : Flag.values()) r.flags.put(f, f.def);
        r.sector = sector;
        r.wallY = Math.min(l1.getBlockY(), l2.getBlockY());
        if (sector) { r.wall = true; buildWall(r); }
        regions.put(name, r); save(); openMenu(p, r);
    }

    // ---------- sciana z barier ----------
    private void buildWall(Region r) {
        World w = Bukkit.getWorld(r.world);
        if (w == null) return;
        for (int x = r.x1; x <= r.x2; x++)
            for (int z = r.z1; z <= r.z2; z++) {
                if (x != r.x1 && x != r.x2 && z != r.z1 && z != r.z2) { z = r.z2 - 1; continue; }
                for (int y = r.wallY - 3; y <= r.wallY + 15; y++) {
                    if (y < w.getMinHeight() || y >= w.getMaxHeight()) continue;
                    Block b = w.getBlockAt(x, y, z);
                    if (b.isReplaceable() && !b.isLiquid()) {
                        b.setType(Material.BARRIER, false);
                        r.placed.add(x + "," + y + "," + z);
                    }
                }
            }
    }

    private void removeWall(Region r) {
        World w = Bukkit.getWorld(r.world);
        if (w == null) return;
        for (String pos : r.placed) {
            String[] t = pos.split(",");
            Block b = w.getBlockAt(Integer.parseInt(t[0]), Integer.parseInt(t[1]), Integer.parseInt(t[2]));
            if (b.getType() == Material.BARRIER) b.setType(Material.AIR, false);
        }
        r.placed.clear();
    }

    // czerwone znaczniki barier widoczne w poblizu gracza
    private void showWalls(Player p) {
        Location l = p.getLocation();
        for (Region r : regions.values()) {
            if (!r.wall || !r.world.equals(p.getWorld().getName())) continue;
            for (int x = Math.max(r.x1, l.getBlockX() - 6); x <= Math.min(r.x2, l.getBlockX() + 6); x++)
                for (int z = Math.max(r.z1, l.getBlockZ() - 6); z <= Math.min(r.z2, l.getBlockZ() + 6); z++) {
                    if (x != r.x1 && x != r.x2 && z != r.z1 && z != r.z2) continue;
                    for (int y = l.getBlockY() - 1; y <= l.getBlockY() + 3; y++) {
                        Block b = p.getWorld().getBlockAt(x, y, z);
                        if (b.getType() == Material.BARRIER)
                            p.spawnParticle(Particle.BLOCK_MARKER, b.getLocation().add(0.5, 0.5, 0.5), 1,
                                    Material.BARRIER.createBlockData());
                    }
                }
        }
    }

    // ---------- GUI sektorow ----------
    private void openList(Player p) {
        ListMenu m = new ListMenu();
        m.inv = Bukkit.createInventory(m, 54, text("&8Sektory"));
        for (Region r : regions.values()) {
            if (!r.sector || m.names.size() >= 53) continue;
            m.inv.setItem(m.names.size(), option(Material.MAP, r.name, (r.x2 - r.x1 + 1) + "x" + (r.z2 - r.z1 + 1)));
            m.names.add(r.name);
        }
        m.inv.setItem(53, option(Material.EMERALD_BLOCK, "Utwórz sektor", "wybierz wymiary"));
        p.openInventory(m.inv);
    }

    private void fillSize(SizeMenu m) {
        m.inv.setItem(10, option(Material.RED_WOOL, "Szerokość (X) -10, shift -1", "" + m.width));
        m.inv.setItem(11, option(Material.LIME_WOOL, "Szerokość (X) +10, shift +1", "" + m.width));
        m.inv.setItem(13, option(Material.EMERALD_BLOCK, "Utwórz tutaj (Ty w środku)", m.width + "x" + m.length));
        m.inv.setItem(15, option(Material.RED_WOOL, "Długość (Z) -10, shift -1", "" + m.length));
        m.inv.setItem(16, option(Material.LIME_WOOL, "Długość (Z) +10, shift +1", "" + m.length));
    }

    @EventHandler
    public void onSectorClick(InventoryClickEvent e) {
        InventoryHolder h = e.getView().getTopInventory().getHolder();
        if (!(h instanceof ListMenu) && !(h instanceof SizeMenu)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p) || !allowed(p)) return;
        int slot = e.getRawSlot();
        if (h instanceof ListMenu list) {
            if (slot >= 0 && slot < list.names.size()) {
                Region r = regions.get(list.names.get(slot));
                if (r != null) openMenu(p, r);
            } else if (slot == 53) {
                SizeMenu m = new SizeMenu();
                m.inv = Bukkit.createInventory(m, 27, text("&8Nowy sektor"));
                fillSize(m);
                p.openInventory(m.inv);
            }
            return;
        }
        SizeMenu m = (SizeMenu) h;
        int step = e.isShiftClick() ? 1 : 10;
        if (slot == 10) m.width -= step;
        else if (slot == 11) m.width += step;
        else if (slot == 15) m.length -= step;
        else if (slot == 16) m.length += step;
        m.width = Math.max(5, Math.min(300, m.width));
        m.length = Math.max(5, Math.min(300, m.length));
        if (slot != 13) { fillSize(m); return; }
        int nr = 1;
        while (regions.containsKey("sektor" + nr)) nr++;
        Location a = p.getLocation().clone().subtract(m.width / 2, 0, m.length / 2);
        Location b = a.clone().add(m.width - 1, 0, m.length - 1);
        create(p, "sektor" + nr, a, b, false, true);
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
        if (m.region.sector)
            m.inv.setItem(17, option(Material.BARRIER, "Ściana z barier", m.region.wall ? "włączona" : "wyłączona"));
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof Menu m)) return;
        e.setCancelled(true);
        int slot = e.getRawSlot();
        if (!(e.getWhoClicked() instanceof Player w && allowed(w))) return;
        if (slot == 17 && m.region.sector) {
            m.region.wall = !m.region.wall;
            if (m.region.wall) buildWall(m.region); else removeWall(m.region);
            save(); fill(m);
            return;
        }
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
        if (h instanceof Menu || h instanceof ListMenu || h instanceof SizeMenu) e.setCancelled(true);
    }

    // ---------- zabezpieczenia ----------
    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteract(PlayerInteractEvent e) {
        Player p = e.getPlayer();
        ItemStack item = e.getItem();
        Block b = e.getClickedBlock();
        if (item != null && item.hasItemMeta() && allowed(p)
                && item.getItemMeta().getPersistentDataContainer().has(wandKey)) {
            e.setCancelled(true);
            if (b == null || e.getHand() != EquipmentSlot.HAND) return;
            if (e.getAction() == Action.LEFT_CLICK_BLOCK) setPos(p, pos1, b.getLocation(), 1);
            else setPos(p, pos2, b.getLocation(), 2);
            return;
        }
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
        if (blocked(e.getPlayer(), e.getFrom(), Flag.PORTALE)) e.setCancelled(true);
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
