package com.novamenu.core;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.regex.Pattern;

public final class NovaMenu extends JavaPlugin implements Listener, CommandExecutor {
    private static final String EDITOR_PREFIX = color("&8NovaMenu Editor: ");
    private static final Pattern VALID_NAME = Pattern.compile("[a-z0-9_-]{1,32}");
    private File menusFile;
    private YamlConfiguration menus;
    private final Map<UUID, PendingInput> pending = new HashMap<>();
    private final Map<UUID, String> editing = new HashMap<>();

    private enum InputType { CREATE, ADD_ITEM, REMOVE_ITEM, TITLE, SIZE, ITEM_COMMAND, PERMISSION }
    private record PendingInput(InputType type, String menu, int slot) {}

    @Override public void onEnable() {
        saveDefaultConfig();
        menusFile = new File(getDataFolder(), "menus.yml");
        if (!menusFile.exists()) {
            try { getDataFolder().mkdirs(); menusFile.createNewFile(); }
            catch (IOException ex) { getLogger().severe("Could not create menus.yml: " + ex.getMessage()); }
        }
        menus = YamlConfiguration.loadConfiguration(menusFile);
        Objects.requireNonNull(getCommand("menu")).setExecutor(this);
        Bukkit.getPluginManager().registerEvents(this, this);
        getLogger().info("NovaMenu enabled. Loaded " + menus.getKeys(false).size() + " menus.");
    }

    @Override public void onDisable() { saveMenus(); pending.clear(); editing.clear(); }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) { sender.sendMessage("This command can only be used in-game."); return true; }
        if (!player.hasPermission(getConfig().getString("settings.admin-permission", "novamenu.admin"))) {
            msg(player, "&cYou do not have permission to manage menus."); return true;
        }
        openMain(player); return true;
    }

    private void openMain(Player player) {
        Inventory inv = Bukkit.createInventory(null, 54, color("&5&lNovaMenu &8- Creator"));
        inv.setItem(13, item(Material.IRON_SWORD, "&a&lCreate Menu", List.of("&7Click to create a new menu", "&8Name becomes its command")));
        int slot = 19;
        for (String key : menus.getKeys(false)) {
            if (slot >= 45) break;
            inv.setItem(slot++, item(Material.CHEST, "&e" + key, List.of("&7Click to edit this menu", "&8Command: /" + key)));
        }
        inv.setItem(49, item(Material.BARRIER, "&cClose", List.of("&7Close this screen")));
        player.openInventory(inv);
    }

    private void openEditor(Player player, String key) {
        ConfigurationSection section = menus.getConfigurationSection(key);
        if (section == null) return;
        Inventory inv = Bukkit.createInventory(null, 54, EDITOR_PREFIX + key);
        int size = section.getInt("size", 27);
        ConfigurationSection items = section.getConfigurationSection("items");
        if (items != null) for (String slotText : items.getKeys(false)) {
            try {
                int slot = Integer.parseInt(slotText);
                if (slot >= 0 && slot < 45) inv.setItem(slot, buildConfiguredItem(items.getConfigurationSection(slotText)));
            } catch (NumberFormatException ignored) { }
        }
        inv.setItem(45, item(Material.PAPER, "&aAdd GUI Item", List.of("&7Chat format: MATERIAL|SLOT|NAME", "&8Example: DIAMOND|10|&bRTP")));
        inv.setItem(46, item(Material.SHEARS, "&cRemove GUI Item", List.of("&7Enter the item slot in chat")));
        inv.setItem(47, item(Material.NAME_TAG, "&eChange Menu Title", List.of("&7Enter the new title in chat")));
        inv.setItem(48, item(Material.CHEST, "&eChange Menu Size", List.of("&7Enter 9, 18, 27, 36, 45 or 54")));
        inv.setItem(49, item(Material.COMMAND_BLOCK, "&dSet Item Commands", List.of("&7Enter: SLOT|player|command", "&7or: SLOT|console|command")));
        inv.setItem(50, item(Material.TRIPWIRE_HOOK, "&bSet Menu Permission", List.of("&7Enter a permission node", "&8or type none")));
        inv.setItem(52, item(Material.BARRIER, "&cDelete Menu", List.of("&7Permanently delete " + key)));
        inv.setItem(53, item(Material.ARROW, "&fBack", List.of("&7Return to creator")));
        player.openInventory(inv);
    }

    private void openCustomMenu(Player player, String key) {
        ConfigurationSection section = menus.getConfigurationSection(key);
        if (section == null) return;
        String permission = section.getString("permission", "");
        if (!permission.isBlank() && !player.hasPermission(permission)) { msg(player, "&cYou do not have permission to open this menu."); return; }
        int size = normalizeSize(section.getInt("size", 27));
        Inventory inv = Bukkit.createInventory(null, size, color(section.getString("title", "&8" + key)));
        ConfigurationSection items = section.getConfigurationSection("items");
        if (items != null) for (String slotText : items.getKeys(false)) {
            try { int slot = Integer.parseInt(slotText); if (slot >= 0 && slot < size) inv.setItem(slot, buildConfiguredItem(items.getConfigurationSection(slotText))); }
            catch (NumberFormatException ignored) { }
        }
        player.openInventory(inv);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        String title = event.getView().getTitle();
        if (title.equals(color("&5&lNovaMenu &8- Creator"))) {
            event.setCancelled(true);
            int slot = event.getRawSlot();
            if (slot == 13) { pending.put(player.getUniqueId(), new PendingInput(InputType.CREATE, "", -1)); player.closeInventory(); msg(player, "&eType the new menu name in chat (example: RTP). Type cancel to stop."); }
            else if (slot == 49) player.closeInventory();
            else if (slot >= 19 && slot < 45) {
                ItemStack clicked = event.getCurrentItem();
                if (clicked != null && clicked.hasItemMeta() && clicked.getItemMeta().hasDisplayName()) {
                    String key = ChatColor.stripColor(clicked.getItemMeta().getDisplayName()).toLowerCase(Locale.ROOT);
                    if (menus.isConfigurationSection(key)) openEditor(player, key);
                }
            }
            return;
        }
        if (title.startsWith(EDITOR_PREFIX)) {
            event.setCancelled(true);
            int raw = event.getRawSlot();
            String key = title.substring(EDITOR_PREFIX.length());
            if (raw < 0 || raw >= 54) return;
            if (raw < 45) {
                if (event.getCurrentItem() != null) {
                    editing.put(player.getUniqueId(), key);
                    pending.put(player.getUniqueId(), new PendingInput(InputType.ITEM_COMMAND, key, raw));
                    player.closeInventory();
                    msg(player, "&eEnter command: player|/spawn OR console|say hello. Type none to cancel.");
                }
                return;
            }
            switch (raw) {
                case 45 -> ask(player, new PendingInput(InputType.ADD_ITEM, key, -1), "&eEnter MATERIAL|SLOT|NAME (example: DIAMOND|10|&bRTP).");
                case 46 -> ask(player, new PendingInput(InputType.REMOVE_ITEM, key, -1), "&eEnter the slot number to remove.");
                case 47 -> ask(player, new PendingInput(InputType.TITLE, key, -1), "&eEnter the new menu title. Use & for colors.");
                case 48 -> ask(player, new PendingInput(InputType.SIZE, key, -1), "&eEnter menu size: 9, 18, 27, 36, 45 or 54.");
                case 49 -> ask(player, new PendingInput(InputType.ITEM_COMMAND, key, -1), "&eEnter SLOT|player|command or SLOT|console|command.");
                case 50 -> ask(player, new PendingInput(InputType.PERMISSION, key, -1), "&eEnter permission node, or none to remove it.");
                case 52 -> { menus.set(key, null); saveMenus(); player.closeInventory(); msg(player, "&aDeleted menu &f" + key + "&a."); openMain(player); }
                case 53 -> openMain(player);
                default -> { }
            }
        }
    }

    @EventHandler public void onDrag(InventoryDragEvent event) {
        String title = event.getView().getTitle();
        if (title.equals(color("&5&lNovaMenu &8- Creator")) || title.startsWith(EDITOR_PREFIX)) event.setCancelled(true);
    }

    @EventHandler public void onChat(AsyncPlayerChatEvent event) {
        Player player = event.getPlayer();
        PendingInput input = pending.remove(player.getUniqueId());
        if (input == null) return;
        event.setCancelled(true);
        String text = event.getMessage().trim();
        Bukkit.getScheduler().runTask(this, () -> processInput(player, input, text));
    }

    private void processInput(Player player, PendingInput input, String text) {
        if (text.equalsIgnoreCase("cancel") || text.equalsIgnoreCase("none") && input.type() != InputType.PERMISSION && input.type() != InputType.ITEM_COMMAND) {
            msg(player, "&7Cancelled."); if (!input.menu().isBlank()) openEditor(player, input.menu()); return;
        }
        String key = input.menu();
        switch (input.type()) {
            case CREATE -> {
                String name = text.toLowerCase(Locale.ROOT);
                if (!VALID_NAME.matcher(name).matches()) { msg(player, "&cUse only letters, numbers, _ or - (max 32). Try /menu again."); return; }
                if (menus.isConfigurationSection(name)) { msg(player, "&cThat menu already exists."); openMain(player); return; }
                menus.set(name + ".title", getConfig().getString("settings.default-title", "&8Custom Menu"));
                menus.set(name + ".size", normalizeSize(getConfig().getInt("settings.default-size", 27)));
                menus.set(name + ".permission", "");
                menus.createSection(name + ".items"); saveMenus();
                msg(player, "&aCreated menu &f" + name + "&a. Its command is &f/" + name + "&a."); openEditor(player, name);
            }
            case ADD_ITEM -> {
                String[] parts = text.split("\\|", 3);
                if (parts.length < 3) { msg(player, "&cFormat: MATERIAL|SLOT|NAME"); openEditor(player, key); return; }
                Material material = Material.matchMaterial(parts[0].trim());
                int slot;
                try { slot = Integer.parseInt(parts[1].trim()); } catch (NumberFormatException ex) { slot = -1; }
                if (material == null || material.isAir() || slot < 0 || slot >= 54) { msg(player, "&cInvalid material or slot (0-53)."); openEditor(player, key); return; }
                String path = key + ".items." + slot;
                menus.set(path + ".material", material.name()); menus.set(path + ".name", parts[2]);
                menus.set(path + ".lore", List.of("&7Click to use this menu item"));
                menus.set(path + ".player-commands", new ArrayList<String>()); menus.set(path + ".console-commands", new ArrayList<String>());
                saveMenus(); msg(player, "&aAdded item in slot " + slot + "."); openEditor(player, key);
            }
            case REMOVE_ITEM -> {
                try { int slot = Integer.parseInt(text); menus.set(key + ".items." + slot, null); saveMenus(); msg(player, "&aRemoved item from slot " + slot + "."); }
                catch (NumberFormatException ex) { msg(player, "&cEnter a valid slot number."); }
                openEditor(player, key);
            }
            case TITLE -> { menus.set(key + ".title", text); saveMenus(); msg(player, "&aMenu title updated."); openEditor(player, key); }
            case SIZE -> {
                try { int size = Integer.parseInt(text); if (size != 9 && size != 18 && size != 27 && size != 36 && size != 45 && size != 54) throw new NumberFormatException(); menus.set(key + ".size", size); saveMenus(); msg(player, "&aMenu size updated."); }
                catch (NumberFormatException ex) { msg(player, "&cSize must be 9, 18, 27, 36, 45 or 54."); }
                openEditor(player, key);
            }
            case ITEM_COMMAND -> {
                String[] parts = text.split("\\|", 3);
                int slot = input.slot(); String type; String command;
                if (slot >= 0) { type = parts.length >= 2 ? parts[0].trim() : ""; command = text; }
                else {
                    if (parts.length != 3) { msg(player, "&cFormat: SLOT|player|command or SLOT|console|command."); openEditor(player, key); return; }
                    try { slot = Integer.parseInt(parts[0].trim()); } catch (NumberFormatException ex) { slot = -1; }
                    type = parts[1].trim(); command = parts[2].trim();
                }
                if (text.equalsIgnoreCase("none")) { openEditor(player, key); return; }
                if (slot < 0 || slot >= 54 || !(type.equalsIgnoreCase("player") || type.equalsIgnoreCase("console")) || command.isBlank()) { msg(player, "&cInvalid command format."); openEditor(player, key); return; }
                String listPath = key + ".items." + slot + (type.equalsIgnoreCase("player") ? ".player-commands" : ".console-commands");
                List<String> list = menus.getStringList(listPath); list.add(command.startsWith("/") ? command.substring(1) : command); menus.set(listPath, list); saveMenus();
                msg(player, "&aCommand added to item slot " + slot + "."); openEditor(player, key);
            }
            case PERMISSION -> { menus.set(key + ".permission", text.equalsIgnoreCase("none") ? "" : text); saveMenus(); msg(player, "&aMenu permission updated."); openEditor(player, key); }
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onMenuCommand(PlayerCommandPreprocessEvent event) {
        String raw = event.getMessage().substring(1).split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        if (menus.isConfigurationSection(raw)) {
            event.setCancelled(true);
            openCustomMenu(event.getPlayer(), raw);
        }
    }

    private void ask(Player player, PendingInput input, String prompt) {
        pending.put(player.getUniqueId(), input); player.closeInventory(); msg(player, prompt);
    }

    private ItemStack buildConfiguredItem(ConfigurationSection section) {
        if (section == null) return new ItemStack(Material.BARRIER);
        Material material = Material.matchMaterial(section.getString("material", "STONE"));
        if (material == null || material.isAir()) material = Material.STONE;
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(color(section.getString("name", "&fMenu Item")));
            List<String> lore = section.getStringList("lore"); if (!lore.isEmpty()) meta.setLore(lore.stream().map(NovaMenu::color).toList());
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private ItemStack item(Material material, String name, List<String> lore) {
        ItemStack stack = new ItemStack(material); ItemMeta meta = stack.getItemMeta();
        if (meta != null) { meta.setDisplayName(color(name)); meta.setLore(lore.stream().map(NovaMenu::color).toList()); stack.setItemMeta(meta); }
        return stack;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onCustomMenuClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        String title = event.getView().getTitle();
        if (title.equals(color("&5&lNovaMenu &8- Creator")) || title.startsWith(EDITOR_PREFIX)) return;
        String key = findMenuByTitle(title);
        if (key == null) return;
        event.setCancelled(true);
        int slot = event.getRawSlot();
        if (slot < 0 || slot >= event.getView().getTopInventory().getSize()) return;
        ConfigurationSection item = menus.getConfigurationSection(key + ".items." + slot);
        if (item == null) return;
        String permission = item.getString("permission", "");
        if (!permission.isBlank() && !player.hasPermission(permission)) { msg(player, "&cYou cannot use this item."); return; }
        for (String command : item.getStringList("player-commands")) player.performCommand(command.startsWith("/") ? command.substring(1) : command);
        for (String command : item.getStringList("console-commands")) Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command.startsWith("/") ? command.substring(1) : command);
    }

    private String findMenuByTitle(String title) {
        for (String key : menus.getKeys(false)) if (color(menus.getString(key + ".title", "&8" + key)).equals(title)) return key;
        return null;
    }

    private int normalizeSize(int size) { return Math.max(9, Math.min(54, ((size + 8) / 9) * 9)); }
    private void msg(Player player, String message) { player.sendMessage(color(getConfig().getString("settings.prefix", "&8[&5NovaMenu&8] &7") + message)); }
    private static String color(String text) { return ChatColor.translateAlternateColorCodes('&', text == null ? "" : text); }
    private void saveMenus() { try { menus.save(menusFile); } catch (IOException ex) { getLogger().severe("Could not save menus.yml: " + ex.getMessage()); } }
}
