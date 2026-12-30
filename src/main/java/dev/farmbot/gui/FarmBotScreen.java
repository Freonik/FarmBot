package dev.farmbot.gui;

import dev.farmbot.config.FarmBotConfig;
import dev.farmbot.core.FarmBot;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** /farmbot gui: click tasks (with editable arguments) and toggle settings. */
public final class FarmBotScreen extends Screen {
	/** A task button: the command, the default arguments and a tooltip. */
	private record Task(String label, String cmd, String args, String help) {}

	private static final List<Task> TASKS = List.of(
			new Task("Mine", "mine", "ancient_debris 64 y10-20", "mine <block> [count] [caves|strip|auto] [y10-20]"),
			new Task("Wood", "wood", "64", "wood [count]"),
			new Task("Farm", "farm", "", "farm [loops] - the field set with setfield"),
			new Task("Animals", "animals", "", "animals [cow|sheep|pig|chicken]"),
			new Task("Webs", "webs", "64", "webs [count]"),
			new Task("Elytra", "elytra", "5 min 5000", "elytra [ships] [min <distance from 0 0>]"),
			new Task("Fly", "fly", "0 0", "fly <x> <z>"),
			new Task("Raid", "raid", "", "raid [raids | <minutes>m]"),
			new Task("Mobs", "mobfarm", "", "mobfarm [minutes | <item> <count>]"),
			new Task("Breeze", "breeze", "", "breeze [rods]"),
			new Task("XP", "xp", "30", "xp <levels> [ores|mobfarm|auto]"),
			new Task("Craft", "craft", "", "craft <item> [count]"),
			new Task("Smelt", "smelt", "all", "smelt [item|all] [count]"),
			new Task("Give", "give", "all", "give <item|all> [count] - trade to you"),
			new Task("Follow", "follow", "Freonik", "follow <player>"),
			new Task("Cities", "endcities", "5", "endcities [n] - list the nearest"));

	private static final List<String[]> QUICK = List.of(
			new String[] {"Stop", "stop"}, new String[] {"Pause", "pause"}, new String[] {"Resume", "resume"},
			new String[] {"Status", "status"}, new String[] {"Come", "come"}, new String[] {"Home", "home"},
			new String[] {"Set home", "sethome"}, new String[] {"Deposit", "deposit"}, new String[] {"Stash", "stash"},
			new String[] {"HUD", "hud"});

	/** Boolean settings: config field, label. */
	private static final List<String[]> TOGGLES = List.of(
			new String[] {"fightBack", "Fight back"}, new String[] {"autoArmor", "Auto armor"},
			new String[] {"autoTotem", "Totem in offhand"}, new String[] {"autoShield", "Shield vs shulkers"},
			new String[] {"dropJunk", "Drop junk blocks"}, new String[] {"useShulkers", "Use shulker boxes"},
			new String[] {"autoDeposit", "Auto deposit"}, new String[] {"autoRespawn", "Auto respawn"},
			new String[] {"resumeAfterDeath", "Resume after death"}, new String[] {"hudEnabled", "HUD"},
			new String[] {"acceptTpaFromOwner", "Accept tpa (owner)"}, new String[] {"acceptTradeFromOwner", "Accept trade (owner)"},
			new String[] {"baritoneTweaks", "Baritone tweaks"});

	/** Arguments typed in are kept while the game runs. */
	private static final Map<String, String> ARGS = new HashMap<>();
	private static boolean settingsPage;

	private final FarmBot bot;
	private String status = "";

	public FarmBotScreen(FarmBot bot) {
		super(Component.literal("FarmBot"));
		this.bot = bot;
	}

	@Override
	protected void init() {
		int cx = width / 2;
		addRenderableWidget(Button.builder(Component.literal(settingsPage ? "Tasks" : "[Tasks]"), b -> page(false))
				.bounds(cx - 102, 18, 100, 18).build());
		addRenderableWidget(Button.builder(Component.literal(settingsPage ? "[Settings]" : "Settings"), b -> page(true))
				.bounds(cx + 2, 18, 100, 18).build());
		if (settingsPage) {
			initSettings(cx);
		} else {
			initTasks(cx);
		}
		addRenderableWidget(Button.builder(Component.literal("Close"), b -> onClose()).bounds(cx - 50, height - 22, 100, 18).build());
	}

	private void initTasks(int cx) {
		int rowH = 20, top = 42;
		// quick actions just above the Close button
		int qw = 52, perRow = Math.max(1, Math.min(QUICK.size(), (width - 12) / (qw + 4)));
		int qRows = (QUICK.size() + perRow - 1) / perRow;
		int qy = height - 26 - 10 - qRows * rowH;
		for (int i = 0; i < QUICK.size(); i++) {
			String[] q = QUICK.get(i);
			int inRow = Math.min(perRow, QUICK.size() - (i / perRow) * perRow);
			int x = cx - (inRow * (qw + 4)) / 2 + (i % perRow) * (qw + 4), y = qy + (i / perRow) * rowH;
			addRenderableWidget(Button.builder(Component.literal(q[0]), b -> run(q[1])).bounds(x, y, qw, 18).build());
		}
		// as few columns as fit between the page buttons and the quick actions
		int avail = qy - 4 - top;
		int cols = 2;
		while (cols < 4 && (TASKS.size() + cols - 1) / cols * rowH > avail + 6) {
			cols++;
		}
		int perCol = (TASKS.size() + cols - 1) / cols;
		int colW = Math.min(250, (width - 8) / cols - 4);
		int labelW = Math.min(72, Math.max(44, colW * 2 / 5));
		int left = cx - (cols * (colW + 4)) / 2;
		for (int i = 0; i < TASKS.size(); i++) {
			Task t = TASKS.get(i);
			int col = i / perCol, row = i % perCol;
			int x = left + col * (colW + 4), y = top + row * rowH;
			EditBox box = new EditBox(font, x + labelW + 2, y, colW - labelW - 2, 18, Component.literal(t.help()));
			box.setMaxLength(120);
			box.setValue(ARGS.getOrDefault(t.cmd(), t.args()));
			String hint = t.help().startsWith(t.cmd()) ? t.help().substring(t.cmd().length()).trim() : t.help();
			box.setHint(Component.literal(hint));
			box.setTooltip(Tooltip.create(Component.literal(t.help())));
			box.setResponder(v -> ARGS.put(t.cmd(), v));
			addRenderableWidget(Button.builder(Component.literal(t.label()), b -> run((t.cmd() + " " + box.getValue()).trim()))
					.bounds(x, y, labelW, 18).tooltip(Component.literal(t.help())).build());
			addRenderableWidget(box);
		}
	}

	private void initSettings(int cx) {
		int perCol = (TOGGLES.size() + 1) / 2;
		for (int i = 0; i < TOGGLES.size(); i++) {
			String[] t = TOGGLES.get(i);
			int col = i / perCol, row = i % perCol;
			int x = cx - 154 + col * 158, y = 42 + row * 21;
			addRenderableWidget(Button.builder(toggleLabel(t), b -> {
				flip(t[0]);
				b.setMessage(toggleLabel(t));
			}).bounds(x, y, 150, 19).build());
		}
	}

	private Component toggleLabel(String[] t) {
		Boolean v = get(t[0]);
		return Component.literal(t[1] + ": " + (v == null ? "?" : v ? "ON" : "OFF"));
	}

	private Boolean get(String field) {
		try {
			return FarmBotConfig.class.getField(field).getBoolean(bot.config());
		} catch (ReflectiveOperationException e) {
			return null;
		}
	}

	private void flip(String field) {
		try {
			var f = FarmBotConfig.class.getField(field);
			f.setBoolean(bot.config(), !f.getBoolean(bot.config()));
			status = bot.saveConfig() ? "Saved" : "Changed (could not save the config file)";
		} catch (ReflectiveOperationException e) {
			status = "Unknown setting " + field;
		}
	}

	private void page(boolean settings) {
		settingsPage = settings;
		rebuildWidgets();
	}

	private void run(String cmd) {
		bot.queueLocalCommand(cmd);
		status = "Sent: " + cmd;
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g) {
		super.extractRenderState(g);
		g.text(font, "FarmBot", width / 2 - font.width("FarmBot") / 2, 6, 0xFF7CFC00, true);
		if (!status.isEmpty()) {
			g.text(font, status, width / 2 - font.width(status) / 2, height - 33, 0xFFFFFFFF, true);
		}
	}

	@Override
	public boolean isPauseScreen() {
		return false; // the bot keeps working with the menu open
	}
}
