package anarchy.ah;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class AhPlugin extends JavaPlugin implements Listener {

    private static class Listing {
        UUID id;
        UUID seller;
        String sellerName;
        ItemStack item;
        int price;
        long expires;
    }

    private static class AhHolder implements InventoryHolder {
        int page;
        final List<Listing> shown = new ArrayList<>();

        @Override
        public Inventory getInventory() {
            return null;
        }
    }

    private final Map<UUID, Listing> listings = new LinkedHashMap<>();
    private final Map<UUID, Integer> earnings = new HashMap<>();
    private final Map<UUID, List<ItemStack>> returns = new HashMap<>();
    private File dataFile;
    private Material currency;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        currency = Material.matchMaterial(getConfig().getString("currency", "DIAMOND"));
        if (currency == null) currency = Material.DIAMOND;

        getDataFolder().mkdirs();
        dataFile = new File(getDataFolder(), "data.yml");
        load();

        getServer().getPluginManager().registerEvents(this, this);

        getServer().getScheduler().runTaskTimer(this, () -> {
            long now = System.currentTimeMillis();
            boolean changed = false;
            Iterator<Listing> it = listings.values().iterator();
            while (it.hasNext()) {
                Listing l = it.next();
                if (l.expires <= now) {
                    returns.computeIfAbsent(l.seller, k -> new ArrayList<>()).add(l.item);
                    it.remove();
                    changed = true;
                }
            }
            if (changed) save();
        }, 1200L, 1200L);
    }

    @Override
    public void onDisable() {
        save();
    }

    // ---------- storage ----------

    private void load() {
        if (!dataFile.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(dataFile);

        ConfigurationSection ls = y.getConfigurationSection("listings");
        if (ls != null) {
            for (String key : ls.getKeys(false)) {
                Listing l = new Listing();
                l.id = UUID.fromString(key);
                l.seller = UUID.fromString(ls.getString(key + ".seller"));
                l.sellerName = ls.getString(key + ".seller-name", "?");
                l.item = ls.getItemStack(key + ".item");
                l.price = ls.getInt(key + ".price");
                l.expires = ls.getLong(key + ".expires");
                if (l.item != null) listings.put(l.id, l);
            }
        }

        ConfigurationSection es = y.getConfigurationSection("earnings");
        if (es != null) {
            for (String key : es.getKeys(false)) {
                earnings.put(UUID.fromString(key), es.getInt(key));
            }
        }

        ConfigurationSection rs = y.getConfigurationSection("returns");
        if (rs != null) {
            for (String key : rs.getKeys(false)) {
                List<ItemStack> items = new ArrayList<>();
                List<?> raw = rs.getList(key);
                if (raw != null) {
                    for (Object o : raw) {
                        if (o instanceof ItemStack s) items.add(s);
                    }
                }
                returns.put(UUID.fromString(key), items);
            }
        }
    }

    private void save() {
        YamlConfiguration y = new YamlConfiguration();
        for (Listing l : listings.values()) {
            String k = "listings." + l.id;
            y.set(k + ".seller", l.seller.toString());
            y.set(k + ".seller-name", l.sellerName);
            y.set(k + ".item", l.item);
            y.set(k + ".price", l.price);
            y.set(k + ".expires", l.expires);
        }
        for (Map.Entry<UUID, Integer> e : earnings.entrySet()) {
            if (e.getValue() > 0) y.set("earnings." + e.getKey(), e.getValue());
        }
        for (Map.Entry<UUID, List<ItemStack>> e : returns.entrySet()) {
            if (!e.getValue().isEmpty()) y.set("returns." + e.getKey(), e.getValue());
        }
        try {
            y.save(dataFile);
        } catch (IOException ex) {
            getLogger().warning("Could not save data.yml: " + ex.getMessage());
        }
    }

    // ---------- commands ----------

    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        if (!(s instanceof Player p)) {
            s.sendMessage("Only players.");
            return true;
        }

        String sub = a.length > 0 ? a[0].toLowerCase() : "";
        switch (sub) {
            case "" -> openGui(p, 0);
            case "sell" -> sell(p, a);
            case "collect" -> collect(p);
            default -> p.sendMessage("§e/ah §7- open  §e/ah sell <price> §7- sell hand item  §e/ah collect");
        }
        return true;
    }

    private void sell(Player p, String[] a) {
        if (a.length < 2) {
            p.sendMessage("§cUsage: /ah sell <price in " + currency.name() + ">");
            return;
        }
        int price;
        try {
            price = Integer.parseInt(a[1]);
        } catch (NumberFormatException ex) {
            p.sendMessage("§cPrice must be a number.");
            return;
        }
        int max = getConfig().getInt("max-price", 100000);
        if (price < 1 || price > max) {
            p.sendMessage("§cPrice must be 1-" + max + ".");
            return;
        }

        ItemStack hand = p.getInventory().getItemInMainHand();
        if (hand.getType().isAir()) {
            p.sendMessage("§cHold an item in your hand.");
            return;
        }

        int maxListings = getConfig().getInt("max-listings", 5);
        long mine = listings.values().stream().filter(l -> l.seller.equals(p.getUniqueId())).count();
        if (mine >= maxListings) {
            p.sendMessage("§cYou can have only " + maxListings + " listings.");
            return;
        }

        Listing l = new Listing();
        l.id = UUID.randomUUID();
        l.seller = p.getUniqueId();
        l.sellerName = p.getName();
        l.item = hand.clone();
        l.price = price;
        l.expires = System.currentTimeMillis() + getConfig().getLong("listing-hours", 48) * 3600_000L;
        listings.put(l.id, l);
        p.getInventory().setItemInMainHand(null);
        save();
        p.sendMessage("§aListed for " + price + " " + currency.name() + ".");
    }

    private void collect(Player p) {
        UUID id = p.getUniqueId();
        int money = earnings.getOrDefault(id, 0);
        List<ItemStack> items = returns.getOrDefault(id, new ArrayList<>());

        if (money <= 0 && items.isEmpty()) {
            p.sendMessage("§7Nothing to collect.");
            return;
        }
        giveCurrency(p, money);
        for (ItemStack it : items) giveItem(p, it);
        earnings.remove(id);
        returns.remove(id);
        save();
        p.sendMessage("§aCollected " + money + " " + currency.name() + " and " + items.size() + " item(s).");
    }

    // ---------- GUI ----------

    private void openGui(Player p, int page) {
        List<Listing> all = new ArrayList<>(listings.values());
        all.sort(Comparator.comparingLong((Listing l) -> l.expires).reversed());

        int pages = Math.max(1, (all.size() + 44) / 45);
        page = Math.max(0, Math.min(page, pages - 1));

        AhHolder h = new AhHolder();
        h.page = page;
        Inventory inv = Bukkit.createInventory(h, 54, "§8Auction House §7(" + (page + 1) + "/" + pages + ")");

        long now = System.currentTimeMillis();
        for (int i = 0; i < 45; i++) {
            int idx = page * 45 + i;
            if (idx >= all.size()) break;
            Listing l = all.get(idx);
            h.shown.add(l);

            ItemStack it = l.item.clone();
            ItemMeta m = it.getItemMeta();
            List<String> lore = m.hasLore() ? new ArrayList<>(m.getLore()) : new ArrayList<>();
            long mins = Math.max(0, (l.expires - now) / 60000);
            lore.add("");
            lore.add("§7Price: §e" + l.price + " " + currency.name());
            lore.add("§7Seller: §f" + l.sellerName);
            lore.add("§7Expires in: §f" + (mins / 60) + "h " + (mins % 60) + "m");
            lore.add("");
            if (l.seller.equals(p.getUniqueId())) {
                lore.add("§cRight-click to cancel");
            } else {
                lore.add("§aClick to buy");
            }
            m.setLore(lore);
            it.setItemMeta(m);
            inv.setItem(i, it);
        }

        ItemStack filler = named(Material.GRAY_STAINED_GLASS_PANE, " ", null);
        for (int i = 45; i < 54; i++) inv.setItem(i, filler);
        inv.setItem(45, named(Material.ARROW, "§ePrevious page", null));
        inv.setItem(53, named(Material.ARROW, "§eNext page", null));
        int money = earnings.getOrDefault(p.getUniqueId(), 0);
        int back = returns.getOrDefault(p.getUniqueId(), new ArrayList<>()).size();
        inv.setItem(49, named(Material.CHEST, "§6Collect",
                "§7Earnings: §e" + money + " " + currency.name() + "\n§7Returned items: §f" + back));

        p.openInventory(inv);
    }

    private ItemStack named(Material m, String name, String lore) {
        ItemStack it = new ItemStack(m);
        ItemMeta meta = it.getItemMeta();
        meta.setDisplayName(name);
        if (lore != null) meta.setLore(List.of(lore.split("\n")));
        it.setItemMeta(meta);
        return it;
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getInventory().getHolder() instanceof AhHolder h)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p)) return;
        if (e.getClickedInventory() != e.getInventory()) return;

        int slot = e.getSlot();
        int page = h.page;

        if (slot == 45) {
            reopen(p, page - 1);
        } else if (slot == 53) {
            reopen(p, page + 1);
        } else if (slot == 49) {
            collect(p);
            reopen(p, page);
        } else if (slot < 45 && slot < h.shown.size()) {
            Listing l = h.shown.get(slot);
            if (!listings.containsKey(l.id)) {
                p.sendMessage("§cThis listing is gone.");
                reopen(p, page);
                return;
            }
            if (l.seller.equals(p.getUniqueId())) {
                if (e.isRightClick()) {
                    listings.remove(l.id);
                    giveItem(p, l.item);
                    save();
                    p.sendMessage("§eListing cancelled.");
                    reopen(p, page);
                }
                return;
            }
            buy(p, l);
            reopen(p, page);
        }
    }

    private void reopen(Player p, int page) {
        Bukkit.getScheduler().runTask(this, () -> openGui(p, page));
    }

    private void buy(Player p, Listing l) {
        if (countCurrency(p) < l.price) {
            p.sendMessage("§cYou need " + l.price + " " + currency.name() + ".");
            return;
        }
        removeCurrency(p, l.price);
        listings.remove(l.id);
        giveItem(p, l.item);
        earnings.merge(l.seller, l.price, Integer::sum);
        save();
        p.sendMessage("§aBought for " + l.price + " " + currency.name() + ".");

        Player seller = Bukkit.getPlayer(l.seller);
        if (seller != null) {
            seller.sendMessage("§6" + p.getName() + " bought your item for " + l.price
                    + " " + currency.name() + ". Use /ah collect.");
        }
    }

    // ---------- helpers ----------

    private void giveItem(Player p, ItemStack it) {
        for (ItemStack rest : p.getInventory().addItem(it).values()) {
            p.getWorld().dropItemNaturally(p.getLocation(), rest);
        }
    }

    private void giveCurrency(Player p, int amount) {
        while (amount > 0) {
            int n = Math.min(64, amount);
            giveItem(p, new ItemStack(currency, n));
            amount -= n;
        }
    }

    private int countCurrency(Player p) {
        int total = 0;
        for (ItemStack s : p.getInventory().getStorageContents()) {
            if (s != null && s.getType() == currency && !s.hasItemMeta()) total += s.getAmount();
        }
        return total;
    }

    private void removeCurrency(Player p, int amount) {
        ItemStack[] c = p.getInventory().getStorageContents();
        for (int i = 0; i < c.length && amount > 0; i++) {
            ItemStack s = c[i];
            if (s == null || s.getType() != currency || s.hasItemMeta()) continue;
            int take = Math.min(s.getAmount(), amount);
            if (take == s.getAmount()) c[i] = null;
            else s.setAmount(s.getAmount() - take);
            amount -= take;
        }
        p.getInventory().setStorageContents(c);
    }
}
