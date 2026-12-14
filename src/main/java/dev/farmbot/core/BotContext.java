package dev.farmbot.core;

import dev.farmbot.chat.ChatIO;
import dev.farmbot.config.FarmBotConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;

/** Everything a module needs for one tick. Only created while a player and level exist. */
public record BotContext(FarmBot bot, Minecraft mc, LocalPlayer player, ClientLevel level, FarmBotConfig cfg,
		ChatIO chat, long tick) {

	public String dimension() {
		return level.dimension().identifier().toString();
	}

	public boolean inHomeDimension() {
		return cfg.home != null && cfg.home.dimension().equals(dimension());
	}
}
