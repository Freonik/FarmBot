package dev.farmbot;

import com.mojang.brigadier.arguments.StringArgumentType;
import dev.farmbot.core.FarmBot;
import dev.farmbot.core.Keys;
import dev.farmbot.core.Log;
import dev.farmbot.hud.FarmBotHud;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.resources.Identifier;

/** Client entrypoint: wires Fabric events to {@link FarmBot}. */
public final class FarmBotClient implements ClientModInitializer {
	private static FarmBot bot;

	public static FarmBot bot() {
		return bot;
	}

	private static volatile boolean openGui;

	public static void requestGui() {
		openGui = true;
	}

	@Override
	public void onInitializeClient() {
		bot = new FarmBot(FabricLoader.getInstance().getConfigDir().resolve("farmbot.json"));

		ClientTickEvents.START_CLIENT_TICK.register(bot::onStartTick);
		ClientTickEvents.END_CLIENT_TICK.register(bot::onEndTick);
		ClientTickEvents.END_CLIENT_TICK.register(mc -> {
			if (openGui && mc.gui.screen() == null) {
				openGui = false;
				mc.gui.setScreen(new dev.farmbot.gui.FarmBotScreen(bot));
			}
		});

		ClientReceiveMessageEvents.CHAT.register((message, signed, sender, params, time) -> {
			try {
				bot.chat().onChat(message, signed, sender, params);
			} catch (RuntimeException e) {
				Log.error("chat handling failed", e);
			}
		});
		ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
			try {
				bot.onGameMessage(message, overlay);
			} catch (RuntimeException e) {
				Log.error("system message handling failed", e);
			}
		});

		ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> bot.onJoin());
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> bot.onDisconnect());

		ClientCommandRegistrationCallback.EVENT.register((dispatcher, buildContext) -> dispatcher.register(
				ClientCommands.literal("farmbot")
						.executes(c -> {
							bot.queueLocalCommand("help");
							return 1;
						})
						.then(ClientCommands.argument("args", StringArgumentType.greedyString())
								.executes(c -> {
									String a = StringArgumentType.getString(c, "args").trim();
									if (a.equalsIgnoreCase("gui") || a.equalsIgnoreCase("menu")) {
										openGui = true; // next tick: the chat screen is still closing now
										return 1;
									}
									bot.queueLocalCommand(a);
									return 1;
								}))));

		Keys.register();
		HudElementRegistry.attachElementBefore(VanillaHudElements.CHAT,
				Identifier.fromNamespaceAndPath("farmbot", "hud"), new FarmBotHud(bot));

		Log.info("FarmBot initialised (config: " + FabricLoader.getInstance().getConfigDir().resolve("farmbot.json") + ")");
	}
}
