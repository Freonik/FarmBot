package dev.farmbot.core;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;

/** Key bindings: emergency stop (default End) and HUD toggle (unbound by default). */
public final class Keys {
	private static KeyMapping stop;
	private static KeyMapping hud;

	private Keys() {
	}

	public static void register() {
		KeyMapping.Category cat = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("farmbot", "main"));
		// Key codes must come from 26.4's own InputConstants (SDL key space), never raw GLFW numbers.
		stop = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.farmbot.stop", InputConstants.KEY_END, cat));
		hud = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.farmbot.hud", InputConstants.KEY_F8, cat));
	}

	private static boolean stopWasDown;
	private static boolean pollingBroken;

	/**
	 * Key clicks are only delivered while no screen is open, so with a screen (chest, chat, death screen,
	 * pause menu) the key state is polled and edge-detected. {@code InputConstants.isKeyDown} takes a
	 * physical scan code ({@code KEYCODE_*}; vanilla's hasShiftDown passes 225/229), whereas key mappings
	 * store key codes ({@code KEY_*}). There is no verified conversion between the two, so polling is only
	 * done for the default binding (End -> {@code KEYCODE_END}); a re-bound stop key works when no screen
	 * is open. Any exception from the poll disables polling for the session instead of crashing.
	 */
	private static boolean polledStopPress(Minecraft mc) {
		boolean down = false;
		if (!pollingBroken && mc.gui.screen() != null) {
			try {
				if (stop.matches(InputConstants.Type.KEYBOARD.getOrCreate(InputConstants.KEY_END))) {
					down = InputConstants.isKeyDown(InputConstants.KEYCODE_END);
				}
			} catch (RuntimeException e) {
				pollingBroken = true;
				Log.error("stop-key polling failed and was disabled (stop key still works without a screen)", e);
			}
		}
		boolean pressed = down && !stopWasDown;
		stopWasDown = down;
		return pressed;
	}

	static void handle(FarmBot bot, Minecraft mc) {
		if (stop == null) {
			return;
		}
		boolean stopPressed = polledStopPress(mc);
		while (stop.consumeClick()) {
			stopPressed = true;
		}
		if (stopPressed) {
			Log.info("Stop key pressed");
			bot.stopFromKey(mc);
		}
		boolean toggle = false;
		while (hud.consumeClick()) {
			toggle = !toggle;
		}
		if (toggle) {
			bot.config().hudEnabled = !bot.config().hudEnabled;
			bot.saveConfig();
		}
	}
}
