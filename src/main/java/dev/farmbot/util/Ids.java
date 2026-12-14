package dev.farmbot.util;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

import java.util.Optional;

/** Registry id helpers (never throw). */
public final class Ids {
	private Ids() {
	}

	public static String of(ItemStack stack) {
		return stack == null || stack.isEmpty() ? "minecraft:air" : of(stack.getItem());
	}

	public static String of(Item item) {
		Identifier id = BuiltInRegistries.ITEM.getKey(item);
		return id == null ? "minecraft:air" : id.toString();
	}

	public static String of(Block block) {
		Identifier id = BuiltInRegistries.BLOCK.getKey(block);
		return id == null ? "minecraft:air" : id.toString();
	}

	/** Looks up a block; empty if the id is malformed or unknown (the defaulted registry returns air). */
	public static Optional<Block> block(String id) {
		Identifier rl = Identifier.tryParse(id);
		if (rl == null) {
			return Optional.empty();
		}
		return BuiltInRegistries.BLOCK.getOptional(rl).filter(b -> b != Blocks.AIR || "minecraft:air".equals(rl.toString()));
	}

	public static Optional<Item> item(String id) {
		Identifier rl = Identifier.tryParse(id);
		if (rl == null) {
			return Optional.empty();
		}
		return BuiltInRegistries.ITEM.getOptional(rl).filter(i -> i != Items.AIR);
	}

	/** "minecraft:diamond" -> "diamond", other namespaces kept. */
	public static String shortId(String id) {
		return id.startsWith("minecraft:") ? id.substring("minecraft:".length()) : id;
	}
}
