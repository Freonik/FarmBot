package dev.farmbot.core;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;

/** Key bindings: emergency stop (default End) and HUD toggle (unbound by default). */
public final class Keys {
	/** GLFW_KEY_END */
	private static final int KEY_END = 269;
	/** InputConstants.UNKNOWN */
	private static final int UNBOUND = -1;

	private static KeyMapping stop;
	private static KeyMapping hud;

	private Keys() {
	}

	public static void register() {
		KeyMapping.Category cat = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("farmbot", "main"));
		stop = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.farmbot.stop", KEY_END, cat));
		hud = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.farmbot.hud", UNBOUND, cat));
	}

	private static boolean stopWasDown;
	private static int cachedStopCode = UNBOUND;
	private static int cacheAge = Integer.MAX_VALUE;

	/** GLFW key code the stop mapping is bound to (keyboard keys only), or {@link #UNBOUND}. */
	private static int stopKeyCode() {
		if (++cacheAge > 20) {
			cacheAge = 0;
			cachedStopCode = UNBOUND;
			// GLFW printable + function key range (GLFW_KEY_SPACE .. GLFW_KEY_LAST)
			for (int code = 32; code <= 348; code++) {
				if (stop.matches(InputConstants.Type.KEYBOARD.getOrCreate(code))) {
					cachedStopCode = code;
					break;
				}
			}
		}
		return cachedStopCode;
	}

	/**
	 * Key clicks are only delivered while no screen is open, so with a screen (chest, chat, death screen,
	 * pause menu) the bound key is polled directly and edge-detected.
	 */
	private static boolean polledStopPress(Minecraft mc) {
		boolean down = false;
		if (mc.gui.screen() != null) {
			int code = stopKeyCode();
			down = code != UNBOUND && InputConstants.isKeyDown(code);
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
