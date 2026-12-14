package dev.farmbot.hud;

import dev.farmbot.core.FarmBot;
import dev.farmbot.core.Log;
import dev.farmbot.task.WorkTask;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Small text overlay with the current task, survival state and counters. */
public final class FarmBotHud implements HudElement {
	private static final int TEXT = 0xFFFFFFFF;
	private static final int TITLE = 0xFF7CFC00;
	private static final int BACKGROUND = 0x80000000;

	private final FarmBot bot;
	private boolean failed;

	public FarmBotHud(FarmBot bot) {
		this.bot = bot;
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g) {
		if (failed) {
			return;
		}
		try {
			draw(g);
		} catch (RuntimeException e) {
			failed = true; // never spam the log every frame
			Log.error("FarmBot HUD failed and was disabled until restart", e);
		}
	}

	private void draw(GuiGraphicsExtractor g) {
		Minecraft mc = Minecraft.getInstance();
		if (!bot.config().hudEnabled || mc.player == null || mc.gui.hud.isHidden()) {
			return;
		}
		List<String> lines = new ArrayList<>();
		WorkTask t = bot.tasks().current();
		lines.add(t == null ? "Task: idle" : "Task: " + t.name());
		if (t != null) {
			lines.add("  " + t.progress() + (t.isSuspended() ? " (paused)" : ""));
		}
		lines.add("Survival: " + (bot.deaths().isDead() ? "dead" : bot.survival().describe()));
		lines.add(String.format(Locale.ROOT, "HP %.0f  Food %d", mc.player.getHealth(), mc.player.getFoodData().getFoodLevel()));
		var s = bot.stats();
		lines.add("Hits " + s.attacks + "  Meals " + s.meals + "  Deposits " + s.deposits + "  Deaths " + s.deaths);
		if (bot.chat().queued() > 0) {
			lines.add("Chat queue: " + bot.chat().queued());
		}

		Font font = mc.font;
		int x = bot.config().hudX;
		int y = bot.config().hudY;
		int width = font.width("FarmBot");
		for (String l : lines) {
			width = Math.max(width, font.width(l));
		}
		int lineH = font.lineHeight + 1;
		g.fill(x - 2, y - 2, x + width + 2, y + lineH * (lines.size() + 1), BACKGROUND);
		g.text(font, "FarmBot", x, y, TITLE, true);
		for (int i = 0; i < lines.size(); i++) {
			g.text(font, lines.get(i), x, y + lineH * (i + 1), TEXT, true);
		}
	}
}
