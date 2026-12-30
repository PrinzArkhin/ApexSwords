package apex;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.command.*;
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
        FANG("Apex Fang", "#FF3B3B"),
        FROST("Frostbite", "#38D9FF"),
        VENOM("Venom Edge", "#8CFF00"),
        THUNDER("Thunder Blade", "#FFD000"),
        VOID("Void Reaper", "#9B30FF"),
        CLEAVER("Apex Cleaver", "#B00020"),
        BREAKER("Shield Breaker", "#FF8C00"),
        GLACIER("Glacier Splitter", "#2F6BFF"),
        DASH("Dash Sword", "#22E55B"),
        DASHMACE("Dash Mace", "#FFE600");

        final String title;
        final String color;
        Sword(String title, String color) { this.title = title; this.color = color; }
    }

    private NamespacedKey key;
    private final Map<String, Integer> hits = new HashMap<>();
    private final Map<UUID, Long> webCooldown = new HashMap<>();
    private final Map<String, Long> dashCooldown = new HashMap<>();
    private final Set<Block> webs = new HashSet<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        key = new NamespacedKey(this, "sword");
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, this::enforceLimit, 20L, 20L);
    }

    @Override
    public void onDisable() {
        webs.forEach(this::removeWeb);
    }

    private ItemStack create(Sword sword) {
        boolean mace = sword == Sword.DASHMACE;
        ItemStack item = new ItemStack(mace ? Material.MACE : Material.NETHERITE_SWORD);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(MiniMessage.miniMessage()
                .deserialize("<gradient:" + sword.color + ":#FFFFFF>" + sword.title)
                .decorate(TextDecoration.BOLD)
                .decoration(TextDecoration.ITALIC, false));
        meta.addEnchant(Enchantment.UNBREAKING, 3, true);
        meta.addEnchant(Enchantment.MENDING, 1, true);
        meta.addEnchant(Enchantment.FIRE_ASPECT, 1, true);
        if (mace) {
            meta.addEnchant(Enchantment.DENSITY, 6, true);
        } else {
            meta.addEnchant(Enchantment.SHARPNESS, 5, true);
            meta.addEnchant(Enchantment.SWEEPING_EDGE, 3, true);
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
            return Arrays.stream(Sword.values())
                    .map(s -> s.name().toLowerCase(Locale.ROOT))
                    .filter(n -> n.startsWith(args[0].toLowerCase(Locale.ROOT)))
                    .toList();
        }
        return null;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) return false;
        Sword sword;
        try {
            sword = Sword.valueOf(args[0].toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return false;
        }
        Player target = args.length > 1 ? getServer().getPlayerExact(args[1])
                : sender instanceof Player p ? p : null;
        if (target == null) {
            sender.sendMessage(Component.text("Player not found.", NamedTextColor.RED));
            return true;
        }
        if (count(target) >= max() || target.getInventory().firstEmpty() == -1) {
            sender.sendMessage(Component.text("No room (max " + max() + " custom weapons).", NamedTextColor.RED));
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

        // 1 heart = 2 damage points
        switch (sword) {
            case CLEAVER -> {
                if (attacker.getHealth() <= 4) e.setDamage(e.getDamage() + getConfig().getDouble("cleaver.bonus-very-low-hp"));
                else if (attacker.getHealth() <= 10) e.setDamage(e.getDamage() + getConfig().getDouble("cleaver.bonus-low-hp"));
            }
            case BREAKER -> {
                if (victim instanceof Player p && p.isBlocking()) {
                    p.setCooldown(Material.SHIELD, ticks("breaker.shield-disable-seconds"));
                    p.clearActiveItem();
                }
            }
            case FANG -> {
                if (nth(attacker, sword, getConfig().getInt("fang.hits"))) attacker.heal(getConfig().getDouble("fang.heal"));
            }
            case FROST -> {
                if (nth(attacker, sword, getConfig().getInt("frost.hits")))
                    victim.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, ticks("frost.seconds"), 1));
            }
            case VENOM -> {
                if (nth(attacker, sword, getConfig().getInt("venom.hits")))
                    victim.addPotionEffect(new PotionEffect(PotionEffectType.POISON, ticks("venom.seconds"), 0));
            }
            case THUNDER -> {
                if (nth(attacker, sword, getConfig().getInt("thunder.hits"))) {
                    victim.getWorld().strikeLightningEffect(victim.getLocation());
                    int hearts = Math.max(1, getConfig().getInt("thunder.max-bonus-hearts"));
                    e.setDamage(e.getDamage() + 2 * ThreadLocalRandom.current().nextInt(1, hearts + 1));
                }
            }
            default -> { }
        }
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent e) {
        Player victim = e.getEntity();
        Player killer = victim.getKiller();
        if (killer == null || type(killer.getInventory().getItemInMainHand()) != Sword.VOID) return;
        if (ThreadLocalRandom.current().nextDouble() >= getConfig().getDouble("void.head-drop-chance")) return;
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
        if (!player.isSneaking() || held != Sword.GLACIER) return;
        long now = System.currentTimeMillis();
        if (now < webCooldown.getOrDefault(player.getUniqueId(), 0L)) {
            player.sendActionBar(Component.text("Web is on cooldown", NamedTextColor.RED));
            return;
        }
        if (!(player.getTargetEntity(getConfig().getInt("glacier.range")) instanceof Player target)) {
            player.sendActionBar(Component.text("Aim at a player", NamedTextColor.RED));
            return;
        }
        Block block = target.getLocation().getBlock();
        if (!block.getType().isAir()) return;
        webCooldown.put(player.getUniqueId(), now + millis("glacier.cooldown-seconds"));
        block.setType(Material.COBWEB);
        webs.add(block);
        getServer().getScheduler().runTaskLater(this, () -> {
            removeWeb(block);
            webs.remove(block);
        }, ticks("glacier.web-seconds"));
    }

    private void dash(Player player, Sword sword) {
        String id = player.getUniqueId() + ":" + sword;
        long now = System.currentTimeMillis();
        long left = dashCooldown.getOrDefault(id, 0L) - now;
        if (left > 0) {
            player.sendActionBar(Component.text("Dash cooldown: " + (left + 999) / 1000 + "s", NamedTextColor.RED));
            return;
        }
        dashCooldown.put(id, now + millis(sword == Sword.DASH ? "dash.sword-cooldown-seconds" : "dash.mace-cooldown-seconds"));
        player.setVelocity(player.getLocation().getDirection().multiply(getConfig().getDouble("dash.power")));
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
