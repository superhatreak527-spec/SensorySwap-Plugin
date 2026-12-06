package com.pvortex.sensoryswap;

import io.papermc.paper.event.player.PlayerJumpEvent;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

public final class SensorySwapPlugin extends JavaPlugin implements Listener, TabExecutor {

    private static final int SWAP_INTERVAL = 120;      // seconds
    private static final int FAKE_SOUND_INTERVAL = 12; // seconds

    private record Eff(PotionEffectType type, int amplifier) {}

    private enum Role {
        BLIND_SCOUT("المستكشف الأعمى", "سرعة فائقة بلا ضرر سقوط... لكنك أعمى ولا تكسر بلوكات",
                NamedTextColor.AQUA, BossBar.Color.BLUE, true, true, false,
                new Eff(PotionEffectType.SPEED, 2),
                new Eff(PotionEffectType.BLINDNESS, 0)),

        HEAVY_MINER("الحفّار الثقيل", "تكسير فوري وقلوب إضافية... لكنك بطيء ولا تقفز",
                NamedTextColor.GOLD, BossBar.Color.YELLOW, false, false, true,
                new Eff(PotionEffectType.HASTE, 3),
                new Eff(PotionEffectType.HEALTH_BOOST, 2),
                new Eff(PotionEffectType.SLOWNESS, 1)),

        PARANOID_GUARD("الحارس المهلوس", "قوة مضاعفة ورؤية ليلية... لكن الأصوات تلاحقك",
                NamedTextColor.RED, BossBar.Color.RED, false, false, false,
                new Eff(PotionEffectType.STRENGTH, 1),
                new Eff(PotionEffectType.NIGHT_VISION, 0));

        final String display;
        final String subtitle;
        final NamedTextColor color;
        final BossBar.Color barColor;
        final boolean noFallDamage;
        final boolean noBlockBreak;
        final boolean noJump;
        final Eff[] effects;

        Role(String display, String subtitle, NamedTextColor color, BossBar.Color barColor,
             boolean noFallDamage, boolean noBlockBreak, boolean noJump, Eff... effects) {
            this.display = display;
            this.subtitle = subtitle;
            this.color = color;
            this.barColor = barColor;
            this.noFallDamage = noFallDamage;
            this.noBlockBreak = noBlockBreak;
            this.noJump = noJump;
            this.effects = effects;
        }
    }

    private final Map<UUID, Role> roles = new HashMap<>();
    private final Map<UUID, BossBar> bars = new HashMap<>();
    private final Random random = new Random();

    private int secondsLeft = SWAP_INTERVAL;
    private int fakeSoundCounter = FAKE_SOUND_INTERVAL;
    private boolean running = true;
    private BukkitTask task;

    // ------------------------------------------------------------------ lifecycle

    @Override
    public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this, this);
        var cmd = getCommand("swap");
        if (cmd != null) {
            cmd.setExecutor(this);
            cmd.setTabCompleter(this);
        }

        // Support /reload: set up everyone already online.
        for (Player p : Bukkit.getOnlinePlayers()) {
            setupPlayer(p);
        }

        task = Bukkit.getScheduler().runTaskTimer(this, this::tick, 20L, 20L);
    }

    @Override
    public void onDisable() {
        if (task != null) task.cancel();
        for (Player p : Bukkit.getOnlinePlayers()) {
            clearRoleEffects(p);
            BossBar bar = bars.get(p.getUniqueId());
            if (bar != null) p.hideBossBar(bar);
        }
        bars.clear();
        roles.clear();
    }

    // ------------------------------------------------------------------ main tick (every second)

    private void tick() {
        if (running) {
            secondsLeft--;
            if (secondsLeft <= 0) {
                swapRoles();
            }
        }

        fakeSoundCounter--;
        if (fakeSoundCounter <= 0) {
            fakeSoundCounter = FAKE_SOUND_INTERVAL;
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (roles.get(p.getUniqueId()) == Role.PARANOID_GUARD) {
                    playFakeSound(p);
                }
            }
        }

        for (Player p : Bukkit.getOnlinePlayers()) {
            ensureEffects(p); // re-applies effects after death, milk, etc.
            updateBar(p);
        }
    }

    // ------------------------------------------------------------------ swapping

    private void swapRoles() {
        List<Player> players = new ArrayList<>(Bukkit.getOnlinePlayers());
        secondsLeft = SWAP_INTERVAL;
        if (players.isEmpty()) return;

        // Balanced pool: cycle through the roles, then shuffle.
        // Retry a few times so nobody keeps the same role when avoidable.
        Role[] all = Role.values();
        List<Role> pool = new ArrayList<>();
        for (int i = 0; i < players.size(); i++) {
            pool.add(all[i % all.length]);
        }
        for (int attempt = 0; attempt < 20; attempt++) {
            Collections.shuffle(pool, random);
            boolean anyRepeat = false;
            for (int i = 0; i < players.size(); i++) {
                if (pool.get(i) == roles.get(players.get(i).getUniqueId())) {
                    anyRepeat = true;
                    break;
                }
            }
            if (!anyRepeat) break;
        }

        for (int i = 0; i < players.size(); i++) {
            assignRole(players.get(i), pool.get(i), true);
        }
    }

    private void assignRole(Player p, Role role, boolean announce) {
        clearRoleEffects(p);
        roles.put(p.getUniqueId(), role);
        ensureEffects(p);
        updateBar(p);

        if (announce) {
            Title title = Title.title(
                    Component.text(role.display, role.color, TextDecoration.BOLD),
                    Component.text(role.subtitle, NamedTextColor.GRAY),
                    Title.Times.times(Duration.ofMillis(300), Duration.ofSeconds(3), Duration.ofMillis(600)));
            p.showTitle(title);
            p.playSound(p.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 1.0f, 1.0f);
        }
    }

    private void setupPlayer(Player p) {
        BossBar bar = BossBar.bossBar(Component.empty(), 1.0f, BossBar.Color.WHITE, BossBar.Overlay.PROGRESS);
        bars.put(p.getUniqueId(), bar);
        p.showBossBar(bar);
        Role role = Role.values()[random.nextInt(Role.values().length)];
        assignRole(p, role, true);
    }

    // ------------------------------------------------------------------ effects

    private void ensureEffects(Player p) {
        Role role = roles.get(p.getUniqueId());
        if (role == null) return;
        for (Eff e : role.effects) {
            PotionEffect cur = p.getPotionEffect(e.type());
            boolean ok = cur != null
                    && cur.getAmplifier() == e.amplifier()
                    && cur.getDuration() == PotionEffect.INFINITE_DURATION;
            if (!ok) {
                p.addPotionEffect(new PotionEffect(
                        e.type(), PotionEffect.INFINITE_DURATION, e.amplifier(), false, false, true));
            }
        }
    }

    /** Removes only the infinite effects this plugin applies (leaves normal potions alone). */
    private void clearRoleEffects(Player p) {
        for (Role role : Role.values()) {
            for (Eff e : role.effects) {
                PotionEffect cur = p.getPotionEffect(e.type());
                if (cur != null && cur.getDuration() == PotionEffect.INFINITE_DURATION) {
                    p.removePotionEffect(e.type());
                }
            }
        }
    }

    // ------------------------------------------------------------------ bossbar

    private void updateBar(Player p) {
        BossBar bar = bars.get(p.getUniqueId());
        Role role = roles.get(p.getUniqueId());
        if (bar == null || role == null) return;

        Component time = running
                ? Component.text(String.format("%d:%02d", secondsLeft / 60, secondsLeft % 60), NamedTextColor.WHITE)
                : Component.text("متوقف ⏸", NamedTextColor.GRAY);

        bar.name(Component.text("الدور: ", NamedTextColor.GRAY)
                .append(Component.text(role.display, role.color, TextDecoration.BOLD))
                .append(Component.text("  |  التبديل القادم: ", NamedTextColor.GRAY))
                .append(time));
        bar.color(role.barColor);
        bar.progress(Math.max(0f, Math.min(1f, secondsLeft / (float) SWAP_INTERVAL)));
    }

    // ------------------------------------------------------------------ hallucinations

    private void playFakeSound(Player p) {
        Sound[] sounds = {
                Sound.ENTITY_CREEPER_PRIMED,
                Sound.ENTITY_ZOMBIE_AMBIENT,
                Sound.ENTITY_ENDERMAN_STARE,
                Sound.ENTITY_ENDERMAN_SCREAM
        };
        Sound sound = sounds[random.nextInt(sounds.length)];
        Location loc = p.getLocation().add(
                random.nextInt(13) - 6,
                random.nextInt(3),
                random.nextInt(13) - 6);
        // Sent to this player only.
        p.playSound(loc, sound, SoundCategory.HOSTILE, 1.0f, 0.9f + random.nextFloat() * 0.2f);
    }

    // ------------------------------------------------------------------ events

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        setupPlayer(e.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        clearRoleEffects(p);
        BossBar bar = bars.remove(p.getUniqueId());
        if (bar != null) p.hideBossBar(bar);
        roles.remove(p.getUniqueId());
    }

    @EventHandler(ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent e) {
        Role role = roles.get(e.getPlayer().getUniqueId());
        if (role != null && role.noBlockBreak) {
            e.setCancelled(true);
            e.getPlayer().sendActionBar(Component.text("ممنوع كسر البلوكات بهذا الدور!", NamedTextColor.RED));
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onFallDamage(EntityDamageEvent e) {
        if (e.getCause() != EntityDamageEvent.DamageCause.FALL) return;
        if (!(e.getEntity() instanceof Player p)) return;
        Role role = roles.get(p.getUniqueId());
        if (role != null && role.noFallDamage) {
            e.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onJump(PlayerJumpEvent e) {
        Role role = roles.get(e.getPlayer().getUniqueId());
        if (role != null && role.noJump) {
            e.setCancelled(true);
        }
    }

    // ------------------------------------------------------------------ /swap command

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("sensoryswap.admin")) {
            sender.sendMessage(Component.text("ما عندك صلاحية.", NamedTextColor.RED));
            return true;
        }
        if (args.length != 1) {
            sender.sendMessage(Component.text("الاستخدام: /swap <now|toggle>", NamedTextColor.YELLOW));
            return true;
        }
        switch (args[0].toLowerCase()) {
            case "now" -> {
                swapRoles();
                sender.sendMessage(Component.text("تم تبديل الأدوار فوراً.", NamedTextColor.GREEN));
            }
            case "toggle" -> {
                running = !running;
                sender.sendMessage(Component.text(
                        running ? "تم تشغيل المؤقت." : "تم إيقاف المؤقت.",
                        running ? NamedTextColor.GREEN : NamedTextColor.RED));
            }
            default -> sender.sendMessage(Component.text("الاستخدام: /swap <now|toggle>", NamedTextColor.YELLOW));
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1 && sender.hasPermission("sensoryswap.admin")) {
            List<String> out = new ArrayList<>();
            for (String s : List.of("now", "toggle")) {
                if (s.startsWith(args[0].toLowerCase())) out.add(s);
            }
            return out;
        }
        return List.of();
    }
}
