package dev.farmbot.core;

import com.mojang.blaze3d.platform.InputConstants;
import org.lwjgl.sdl.SDLKeyboard;

import java.nio.ByteBuffer;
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
	 * pause menu) the stop key is polled and edge-detected.
	 *
	 * <p>26.4 facts (javap): key mappings store SDL scan codes ({@code KEY_END} = 77, {@code KEY_F8} = 65,
	 * {@code UNKNOWN} = keyboard key 0); {@code InputConstants.isKeyDown(int)} indexes
	 * {@code SDL_GetKeyboardState()} without a bounds check, and {@code KeyMapping.setAll} calls it for
	 * every keyboard mapping whose value is not 0. So a code is only polled if it is a keyboard key with
	 * {@code 0 < code < buffer.limit()} of that very buffer.
	 */
	private static boolean polledStopPress(Minecraft mc) {
		boolean down = false;
		if (!pollingBroken && mc.gui.screen() != null) {
			try {
				InputConstants.Key key = KeyMappingHelper.getBoundKeyOf(stop);
				if (key != null && key.getType() == InputConstants.Type.KEYBOARD && isPollable(key.getValue())) {
					down = InputConstants.isKeyDown(key.getValue());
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

	/** True if {@code code} is a valid index into SDL's current keyboard state buffer (0 = unknown key). */
	static boolean isPollable(int code) {
		ByteBuffer state = SDLKeyboard.SDL_GetKeyboardState();
		return state != null && code > 0 && code < state.limit();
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
