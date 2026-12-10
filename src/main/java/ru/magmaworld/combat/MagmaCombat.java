package ru.magmaworld.combat;

import io.papermc.paper.scoreboard.numbers.NumberFormat;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityToggleGlideEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scoreboard.*;
import org.jetbrains.annotations.NotNull;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class MagmaCombat extends JavaPlugin implements Listener {

    private final Map<UUID, Long> combatTimers = new ConcurrentHashMap<>();
    private final Map<UUID, Map<UUID, Long>> playerOpponents = new ConcurrentHashMap<>();
    private final Map<UUID, BossBar> activeBossBars = new ConcurrentHashMap<>();
    private final Map<UUID, Scoreboard> previousScoreboards = new ConcurrentHashMap<>();
    private final Map<UUID, Scoreboard> combatScoreboards = new ConcurrentHashMap<>();

    private final MiniMessage mm = MiniMessage.miniMessage();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        getServer().getPluginManager().registerEvents(this, this);

        Bukkit.getScheduler().runTaskTimer(this, () -> {
            long now = System.currentTimeMillis();
            int maxDuration = getConfig().getInt("combat-time", 30);
            Iterator<Map.Entry<UUID, Long>> iterator = combatTimers.entrySet().iterator();

            while (iterator.hasNext()) {
                Map.Entry<UUID, Long> entry = iterator.next();
                UUID uuid = entry.getKey();
                Player player = Bukkit.getPlayer(uuid);

                if (player == null || !player.isOnline()) {
                    cleanupPlayer(uuid, null);
                    iterator.remove();
                    continue;
                }

                long remainingMillis = entry.getValue() - now;
                if (remainingMillis <= 0) {
                    iterator.remove();
                    cleanupPlayer(uuid, player);
                    sendMsg(player, "messages.leave-combat");
                } else {
                    long seconds = (long) Math.ceil(remainingMillis / 1000.0);
                    float progress = Math.max(0.0f, Math.min(1.0f, (float) remainingMillis / (maxDuration * 1000L)));

                    Map<UUID, Long> opps = playerOpponents.get(uuid);
                    if (opps != null) {
                        opps.entrySet().removeIf(e -> e.getValue() <= now || Bukkit.getPlayer(e.getKey()) == null);
                    }

                    updateBossBar(player, seconds, progress);
                    updateScoreboard(player, seconds);
                }
            }
        }, 5L, 5L);
    }

    @Override
    public void onDisable() {
        for (UUID uuid : new HashSet<>(combatTimers.keySet())) {
            cleanupPlayer(uuid, Bukkit.getPlayer(uuid));
        }
    }

    public void tagPlayer(Player player, Player opponent) {
        if (player.hasPermission("magmacombat.bypass")) return;
        if (player.getGameMode() == GameMode.CREATIVE || player.getGameMode() == GameMode.SPECTATOR) return;

        int duration = getConfig().getInt("combat-time", 30);
        long expireTime = System.currentTimeMillis() + (duration * 1000L);
        boolean wasInCombat = isInCombat(player);

        combatTimers.put(player.getUniqueId(), expireTime);

        if (opponent != null && !opponent.equals(player)) {
            playerOpponents.computeIfAbsent(player.getUniqueId(), k -> new ConcurrentHashMap<>())
                    .put(opponent.getUniqueId(), expireTime);
        }

        if (!wasInCombat) {
            String msg = getConfig().getString("messages.enter-combat", "")
                    .replace("{time}", String.valueOf(duration));
            if (!msg.isEmpty()) {
                player.sendMessage(mm.deserialize(msg));
            }
            setupVisuals(player, duration);
        }

        if (getConfig().getBoolean("restrictions.disable-fly", true) && player.getAllowFlight()) {
            player.setFlying(false);
            player.setAllowFlight(false);
        }

        if (getConfig().getBoolean("restrictions.disable-elytra", true) && player.isGliding()) {
            player.setGliding(false);
            sendMsg(player, "messages.elytra-blocked");
        }
    }

    private void setupVisuals(Player player, int duration) {
        UUID uuid = player.getUniqueId();

        if (getConfig().getBoolean("bossbar.enabled", true)) {
            BossBar.Color color;
            BossBar.Overlay overlay;
            try {
                color = BossBar.Color.valueOf(getConfig().getString("bossbar.color", "RED").toUpperCase());
            } catch (Exception e) {
                color = BossBar.Color.RED;
            }
            try {
                overlay = BossBar.Overlay.valueOf(getConfig().getString("bossbar.style", "SOLID").toUpperCase());
            } catch (Exception e) {
                overlay = BossBar.Overlay.PROGRESS;
            }

            String titleRaw = getConfig().getString("bossbar.title", "")
                    .replace("{time}", String.valueOf(duration));
            BossBar bar = BossBar.bossBar(mm.deserialize(titleRaw), 1.0f, color, overlay);
            activeBossBars.put(uuid, bar);
            player.showBossBar(bar);
        }

        if (getConfig().getBoolean("scoreboard.enabled", true)) {
            previousScoreboards.put(uuid, player.getScoreboard());
            Scoreboard sb = Bukkit.getScoreboardManager().getNewScoreboard();
            String sbTitle = getConfig().getString("scoreboard.title", "<red>PVP</red>");
            Objective obj = sb.registerNewObjective("magmapvp", Criteria.DUMMY, mm.deserialize(sbTitle));
            obj.setDisplaySlot(DisplaySlot.SIDEBAR);
            try {
                obj.numberFormat(NumberFormat.blank());
            } catch (Throwable ignored) {}

            combatScoreboards.put(uuid, sb);
            player.setScoreboard(sb);
            updateScoreboard(player, duration);
        }
              }
      private void updateBossBar(Player player, long seconds, float progress) {
        BossBar bar = activeBossBars.get(player.getUniqueId());
        if (bar != null) {
            String titleRaw = getConfig().getString("bossbar.title", "")
                    .replace("{time}", String.valueOf(seconds));
            bar.name(mm.deserialize(titleRaw));
            bar.progress(progress);
        }
    }

    private void updateScoreboard(Player player, long seconds) {
        Scoreboard sb = combatScoreboards.get(player.getUniqueId());
        if (sb == null) return;

        if (!player.getScoreboard().equals(sb)) {
            player.setScoreboard(sb);
        }

        Objective obj = sb.getObjective("magmapvp");
        if (obj == null) return;

        List<String> templateLines = getConfig().getStringList("scoreboard.lines");
        List<String> finalLines = new ArrayList<>();

        Map<UUID, Long> opps = playerOpponents.get(player.getUniqueId());
        String oppFormat = getConfig().getString("scoreboard.opponent-format", " <red>⚔</red> <white>{name}</white> <red>{hp}❤</red>");
        String noOpps = getConfig().getString("scoreboard.no-opponents", " <gray>Нет целей</gray>");

        for (String line : templateLines) {
            if (line.contains("{opponents}")) {
                if (opps == null || opps.isEmpty()) {
                    finalLines.add(noOpps);
                } else {
                    int count = 0;
                    for (UUID oppId : opps.keySet()) {
                        if (count >= 5) break;
                        Player oppPlayer = Bukkit.getPlayer(oppId);
                        if (oppPlayer != null && oppPlayer.isOnline()) {
                            int hp = (int) Math.ceil(oppPlayer.getHealth() + oppPlayer.getAbsorptionAmount());
                            String formattedOpp = oppFormat
                                    .replace("{name}", oppPlayer.getName())
                                    .replace("{hp}", String.valueOf(hp));
                            finalLines.add(formattedOpp);
                            count++;
                        }
                    }
                    if (count == 0) {
                        finalLines.add(noOpps);
                    }
                }
            } else {
                finalLines.add(line.replace("{time}", String.valueOf(seconds)));
            }
        }

        for (String entry : new HashSet<>(sb.getEntries())) {
            sb.resetScores(entry);
        }

        List<ChatColor> colors = Arrays.asList(ChatColor.values());
        int score = finalLines.size();
        for (int i = 0; i < finalLines.size(); i++) {
            String rawLine = finalLines.get(i);
            Component comp = mm.deserialize(rawLine);
            String uniqueId = colors.get(i % colors.size()).toString() + ChatColor.RESET;

            Team team = sb.getTeam("line_" + i);
            if (team == null) {
                team = sb.registerNewTeam("line_" + i);
            }
            team.prefix(comp);
            if (!team.hasEntry(uniqueId)) {
                team.addEntry(uniqueId);
            }
            obj.getScore(uniqueId).setScore(score--);
        }
    }

    private void cleanupPlayer(UUID uuid, Player player) {
        playerOpponents.remove(uuid);
        combatScoreboards.remove(uuid);

        BossBar bar = activeBossBars.remove(uuid);
        if (bar != null && player != null && player.isOnline()) {
            player.hideBossBar(bar);
        }

        Scoreboard prev = previousScoreboards.remove(uuid);
        if (player != null && player.isOnline()) {
            if (prev != null) {
                player.setScoreboard(prev);
            } else {
                player.setScoreboard(Bukkit.getScoreboardManager().getMainScoreboard());
            }
        }
    }

    public boolean isInCombat(Player player) {
        Long end = combatTimers.get(player.getUniqueId());
        return end != null && end > System.currentTimeMillis();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player victim)) return;

        Player attacker = null;
        Entity damager = event.getDamager();

        if (damager instanceof Player p) {
            attacker = p;
        } else if (damager instanceof Projectile proj && proj.getShooter() instanceof Player p) {
            attacker = p;
        }

        if (attacker != null && !attacker.equals(victim)) {
            tagPlayer(victim, attacker);
            tagPlayer(attacker, victim);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();
        if (isInCombat(player)) {
            combatTimers.remove(uuid);
            cleanupPlayer(uuid, player);
            player.setHealth(0.0);

            String broadcast = getConfig().getString("messages.quit-broadcast", "")
                    .replace("{player}", player.getName());
            if (!broadcast.isEmpty()) {
                Bukkit.broadcast(mm.deserialize(broadcast));
            }
        }
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        Player player = event.getEntity();
        UUID uuid = player.getUniqueId();
        if (combatTimers.remove(uuid) != null) {
            cleanupPlayer(uuid, player);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        Player player = event.getPlayer();
        if (!isInCombat(player)) return;

        if (getConfig().getBoolean("restrictions.block-all-commands", true)) {
            String msgWithoutSlash = event.getMessage().substring(1).trim();
            String rawCmd = msgWithoutSlash.contains(" ")
                    ? msgWithoutSlash.substring(0, msgWithoutSlash.indexOf(" ")).toLowerCase()
                    : msgWithoutSlash.toLowerCase();

            List<String> allowed = getConfig().getStringList("restrictions.allowed-commands");
            for (String allow : allowed) {
                if (rawCmd.equalsIgnoreCase(allow)) {
                    return;
                }
            }
            event.setCancelled(true);
            sendMsg(player, "messages.command-blocked");
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onGlide(EntityToggleGlideEvent event) {
        if (event.getEntity() instanceof Player player && event.isGliding()) {
            if (isInCombat(player) && getConfig().getBoolean("restrictions.disable-elytra", true)) {
                event.setCancelled(true);
                sendMsg(player, "messages.elytra-blocked");
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onItemUse(PlayerInteractEvent event) {
        Player player = event.getPlayer();
        if (!isInCombat(player) || event.getItem() == null) return;

        Material type = event.getItem().getType();
        if (type == Material.ENDER_PEARL && getConfig().getBoolean("restrictions.disable-ender-pearl", false)) {
            event.setCancelled(true);
            sendMsg(player, "messages.item-blocked");
        } else if (type == Material.CHORUS_FRUIT && getConfig().getBoolean("restrictions.disable-chorus", true)) {
            event.setCancelled(true);
            sendMsg(player, "messages.item-blocked");
        }
    }

    private void sendMsg(Player player, String path) {
        String raw = getConfig().getString(path, "");
        if (!raw.isEmpty()) {
            player.sendMessage(mm.deserialize(raw));
        }
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String... args) {
        if (!sender.hasPermission("magmacombat.admin")) {
            if (sender instanceof Player p) sendMsg(p, "messages.no-perm");
            return true;
        }
        reloadConfig();
        String msg = getConfig().getString("messages.reloaded", "");
        if (!msg.isEmpty()) {
            sender.sendMessage(mm.deserialize(msg));
        }
        return true;
    }
                  }
