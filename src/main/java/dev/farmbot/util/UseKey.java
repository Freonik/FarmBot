package dev.farmbot.util;

import net.minecraft.client.Minecraft;

/**
 * Holds the vanilla "use" key while FarmBot is using an item (eating, raising a shield), because the
 * client stops using an item as soon as the key is not down. Released at the start of the next tick
 * once the use has finished, so vanilla never starts a second (unintended) use.
 */
public final class UseKey {
	private static boolean held;

	private UseKey() {
	}

	public static void hold(Minecraft mc) {
		mc.options.keyUse.setDown(true);
		held = true;
	}

	public static void release(Minecraft mc) {
		if (held) {
			held = false;
			try {
				mc.options.keyUse.setDown(false);
			} catch (RuntimeException ignored) {
				// options always exist on a running client; nothing else to do
			}
		}
	}

	public static boolean isHeld() {
		return held;
	}

	/** Called from START_CLIENT_TICK, before vanilla processes key bindings. */
	public static void onStartTick(Minecraft mc) {
		if (held && (mc.player == null || !mc.player.isUsingItem())) {
			release(mc);
		}
	}
}
