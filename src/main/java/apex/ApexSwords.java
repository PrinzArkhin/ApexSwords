package apex;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.command.*;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

public class ApexSwords extends JavaPlugin implements Listener {
    private enum Sword {
        FANG, FROST, VENOM, THUNDER, VOID, CLEAVER, BREAKER, GLACIER, DASH, DASHMACE;

        String path() { return "weapons." + name().toLowerCase(Locale.ROOT) + "."; }
    }

    private NamespacedKey key;
    private final Map<String, Integer> hits = new HashMap<>();
    private final Map<UUID, Long> webCooldown = new HashMap<>();
    private final Map<String, Long> dashCooldown = new HashMap<>();
    private final Map<UUID, Long> breakerCooldown = new HashMap<>();
    private final Map<UUID, Long> breakerActive = new HashMap<>();
    private final Set<Block> webs = new HashSet<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        key = new NamespacedKey(this, "sword");
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, this::enforceLimit, 20L, 20L);
        getServer().getScheduler().runTaskTimer(this, this::showTimers, 1L, 4L);
    }

    @Override
    public void onDisable() {
        webs.forEach(this::removeWeb);
    }

    private Component text(String raw) {
        return MiniMessage.miniMessage().deserialize(raw)
                .decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

    private Component message(String name, long value) {
        return text(Objects.requireNonNullElse(getConfig().getString("messages." + name), "")
                .replace("{max}", String.valueOf(value))
                .replace("{time}", String.valueOf(value)));
    }

    private String fill(Sword sword, String line) {
        ConfigurationSection section = getConfig().getConfigurationSection("weapons." + sword.name().toLowerCase(Locale.ROOT));
        if (section == null) return line;
        for (String option : section.getKeys(false)) {
            line = line.replace("{" + option + "}", String.valueOf(section.get(option)));
        }
        return line;
    }

    private ItemStack create(Sword sword) {
        Material material = Material.matchMaterial(getConfig().getString(sword.path() + "material", ""));
        if (material == null || !material.isItem() || material.isAir()) material = Material.NETHERITE_SWORD;
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(text(getConfig().getString(sword.path() + "name", sword.name())));
        meta.lore(getConfig().getStringList(sword.path() + "lore").stream()
                .map(line -> text(fill(sword, line)))
                .toList());
        ConfigurationSection enchants = getConfig().getConfigurationSection(sword.path() + "enchants");
        if (enchants != null) {
            for (String id : enchants.getKeys(false)) {
                Enchantment enchant = Registry.ENCHANTMENT.get(NamespacedKey.minecraft(id.toLowerCase(Locale.ROOT)));
                if (enchant == null) getLogger().warning("Unknown enchant: " + id);
                else if (enchants.getInt(id) > 0) meta.addEnchant(enchant, enchants.getInt(id), true);
            }
        }
        meta.getPersistentDataContainer().set(key, PersistentDataType.STRING, sword.name());
        item.setItemMeta(meta);
        return item;
    }

    private Sword type(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return null;
        String id = item.getItemMeta().getPersistentDataContainer().get(key, PersistentDataType.STRING);
        return id == null ? null : Sword.valueOf(id);
    }

    private int max() {
        return getConfig().getInt("max-weapons");
    }

    private int ticks(String path) {
        return (int) (getConfig().getDouble(path) * 20);
    }

    private long millis(String path) {
        return (long) (getConfig().getDouble(path) * 1000);
    }

    private long count(Player player) {
        return Arrays.stream(player.getInventory().getContents()).filter(i -> type(i) != null).count();
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            return java.util.stream.Stream.concat(Arrays.stream(Sword.values())
                    .map(s -> s.name().toLowerCase(Locale.ROOT)), java.util.stream.Stream.of("reload"))
                    .filter(n -> n.startsWith(args[0].toLowerCase(Locale.ROOT)))
                    .toList();
        }
        return null;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) return false;
        if (args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission("apexswords.reload")) return true;
            reloadConfig();
            sender.sendMessage(message("reloaded", 0));
            return true;
        }
        Sword sword;
        try {
            sword = Sword.valueOf(args[0].toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return false;
        }
        Player target = args.length > 1 ? getServer().getPlayerExact(args[1])
                : sender instanceof Player p ? p : null;
        if (target == null) {
            sender.sendMessage(message("player-not-found", 0));
            return true;
        }
        if (count(target) >= max() || target.getInventory().firstEmpty() == -1) {
            sender.sendMessage(message("no-room", max()));
            return true;
        }
        target.getInventory().addItem(create(sword));
        return true;
    }

    private boolean nth(Player player, Sword sword, int n) {
        String id = player.getUniqueId() + ":" + sword;
        int value = hits.merge(id, 1, Integer::sum);
        if (value < n) return false;
        hits.remove(id);
        return true;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent e) {
        if (e.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK) return;
        if (!(e.getDamager() instanceof Player attacker)) return;
        if (!(e.getEntity() instanceof LivingEntity victim)) return;
        Sword sword = type(attacker.getInventory().getItemInMainHand());
        if (sword == null) return;

        // 2 damage points = 1 heart
        String path = sword.path();
        switch (sword) {
            case CLEAVER -> {
                if (attacker.getHealth() <= getConfig().getDouble(path + "very-low-hp"))
                    e.setDamage(e.getDamage() + getConfig().getDouble(path + "very-low-hp-bonus"));
                else if (attacker.getHealth() <= getConfig().getDouble(path + "low-hp"))
                    e.setDamage(e.getDamage() + getConfig().getDouble(path + "low-hp-bonus"));
            }
            case BREAKER -> {
                if (victim instanceof Player p && p.isBlocking()
                        && System.currentTimeMillis() < breakerActive.getOrDefault(attacker.getUniqueId(), 0L)) {
                    // one tick later, so the axe's own shorter disable does not replace this one
                    getServer().getScheduler().runTaskLater(this, () -> {
                        p.setCooldown(Material.SHIELD, ticks(path + "disable-seconds"));
                        p.clearActiveItem();
                    }, 1L);
                }
            }
            case FANG -> {
                if (nth(attacker, sword, getConfig().getInt(path + "hits"))) attacker.heal(getConfig().getDouble(path + "heal"));
            }
            case FROST -> {
                if (nth(attacker, sword, getConfig().getInt(path + "hits"))) effect(victim, PotionEffectType.SLOWNESS, path);
            }
            case VENOM -> {
                if (nth(attacker, sword, getConfig().getInt(path + "hits"))) effect(victim, PotionEffectType.POISON, path);
            }
            case THUNDER -> {
                if (nth(attacker, sword, getConfig().getInt(path + "hits"))) {
                    victim.getWorld().strikeLightningEffect(victim.getLocation());
                    int min = Math.max(0, getConfig().getInt(path + "min-damage"));
                    int max = Math.max(min, getConfig().getInt(path + "max-damage"));
                    e.setDamage(e.getDamage() + ThreadLocalRandom.current().nextInt(min, max + 1));
                }
            }
            default -> { }
        }
    }

    private void effect(LivingEntity victim, PotionEffectType type, String path) {
        int amplifier = Math.max(0, getConfig().getInt(path + "level") - 1);
        victim.addPotionEffect(new PotionEffect(type, ticks(path + "seconds"), amplifier));
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent e) {
        Player victim = e.getEntity();
        Player killer = victim.getKiller();
        if (killer == null || type(killer.getInventory().getItemInMainHand()) != Sword.VOID) return;
        if (ThreadLocalRandom.current().nextDouble() * 100 >= getConfig().getDouble("weapons.void.chance")) return;
        ItemStack head = new ItemStack(Material.PLAYER_HEAD);
        SkullMeta meta = (SkullMeta) head.getItemMeta();
        meta.setPlayerProfile(victim.getPlayerProfile());
        head.setItemMeta(meta);
        killer.getInventory().addItem(head).values()
                .forEach(left -> killer.getWorld().dropItem(killer.getLocation(), left));
    }

    @EventHandler
    public void onRightClick(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Player player = e.getPlayer();
        Sword held = type(e.getItem());
        if (held == Sword.DASH || held == Sword.DASHMACE) {
            dash(player, held);
            return;
        }
        if (player.isSneaking() && held == Sword.BREAKER) {
            activateBreaker(player);
            return;
        }
        if (!player.isSneaking() || held != Sword.GLACIER) return;
        long now = System.currentTimeMillis();
        if (now < webCooldown.getOrDefault(player.getUniqueId(), 0L)) {
            player.sendActionBar(message("web-cooldown", (webCooldown.get(player.getUniqueId()) - now + 999) / 1000));
            return;
        }
        if (!(player.getTargetEntity(getConfig().getInt("weapons.glacier.range")) instanceof Player target)) {
            player.sendActionBar(message("aim-at-player", 0));
            return;
        }
        Block block = target.getLocation().getBlock();
        if (!block.getType().isAir()) return;
        webCooldown.put(player.getUniqueId(), now + millis("weapons.glacier.cooldown-seconds"));
        block.setType(Material.COBWEB);
        webs.add(block);
        getServer().getScheduler().runTaskLater(this, () -> {
            removeWeb(block);
            webs.remove(block);
        }, ticks("weapons.glacier.web-seconds"));
    }

    private void activateBreaker(Player player) {
        UUID id = player.getUniqueId();
        long now = System.currentTimeMillis();
        if (now < breakerCooldown.getOrDefault(id, 0L)) return;
        breakerCooldown.put(id, now + millis(Sword.BREAKER.path() + "cooldown-seconds"));
        breakerActive.put(id, now + millis(Sword.BREAKER.path() + "active-seconds"));
    }

    private void dash(Player player, Sword sword) {
        String id = player.getUniqueId() + ":" + sword;
        long now = System.currentTimeMillis();
        long left = dashCooldown.getOrDefault(id, 0L) - now;
        if (left > 0) {
            player.sendActionBar(message("dash-cooldown", (left + 999) / 1000));
            return;
        }
        dashCooldown.put(id, now + millis(sword.path() + "cooldown-seconds"));
        player.setVelocity(player.getLocation().getDirection().multiply(getConfig().getDouble(sword.path() + "power")));
    }

    private void showTimers() {
        long now = System.currentTimeMillis();
        for (Player player : getServer().getOnlinePlayers()) {
            Sword held = type(player.getInventory().getItemInMainHand());
            List<Component> parts = new ArrayList<>();
            UUID id = player.getUniqueId();
            addTimer(parts, dashCooldown.getOrDefault(id + ":" + Sword.DASH, 0L) - now,
                    held == Sword.DASH, "dash");
            addTimer(parts, dashCooldown.getOrDefault(id + ":" + Sword.DASHMACE, 0L) - now,
                    held == Sword.DASHMACE, "mace");
            addTimer(parts, webCooldown.getOrDefault(id, 0L) - now, held == Sword.GLACIER, "web");
            long active = breakerActive.getOrDefault(id, 0L) - now;
            if (active > 0) parts.add(message("breaker-active", (active + 999) / 1000));
            else addTimer(parts, breakerCooldown.getOrDefault(id, 0L) - now, held == Sword.BREAKER, "breaker");
            if (!parts.isEmpty())
                player.sendActionBar(Component.join(JoinConfiguration.separator(text(" <dark_gray>| ")), parts));
        }
    }

    private void addTimer(List<Component> parts, long left, boolean holding, String name) {
        if (left > 0) parts.add(message(name + "-cooldown", (left + 999) / 1000));
        else if (holding) parts.add(message(name + "-ready", 0));
    }

    private void removeWeb(Block block) {
        if (block.getType() == Material.COBWEB) block.setType(Material.AIR);
    }

    @EventHandler(ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent e) {
        if (e.getEntity() instanceof Player p && type(e.getItem().getItemStack()) != null && count(p) >= max())
            e.setCancelled(true);
    }

    private void enforceLimit() {
        for (Player player : getServer().getOnlinePlayers()) {
            ItemStack[] contents = player.getInventory().getContents();
            int found = 0;
            for (int slot = 0; slot < contents.length; slot++) {
                if (type(contents[slot]) == null || ++found <= max()) continue;
                player.getInventory().setItem(slot, null);
                player.getWorld().dropItem(player.getLocation(), contents[slot]);
            }
        }
    }
}
