package dev.farmbot.survival;

import dev.farmbot.core.BotContext;
import dev.farmbot.core.Log;
import dev.farmbot.logic.Events;
import dev.farmbot.logic.FoodChooser;
import dev.farmbot.util.Ids;
import dev.farmbot.util.InventoryUtil;
import dev.farmbot.util.UseKey;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

/** Eats the best available food when hungry (or hurt and not full). */
public final class EatModule implements SurvivalModule {
	private enum Phase { SELECT, EATING, AFTER }

	private static final int EAT_TIMEOUT = 100;
	private static final int FAIL_COOLDOWN = 200;
	private static final int SELECT_TIMEOUT = 20;

	private final FleeModule flee;
	private Phase phase = Phase.SELECT;
	private long phaseStart;
	private long cooldownUntil;
	private int foodBefore;
	private String eating = "";
	private InteractionHand hand = InteractionHand.MAIN_HAND;
	private boolean noFoodReported;

	public EatModule(FleeModule flee) {
		this.flee = flee;
	}

	@Override
	public String name() {
		return "eat";
	}

	@Override
	public int priority() {
		return 70;
	}

	private boolean emergency(BotContext ctx) {
		return ctx.player().getHealth() <= ctx.cfg().fleeHealth;
	}

	private boolean hungry(BotContext ctx) {
		var p = ctx.player();
		if (p.getAbilities().invulnerable || p.isSpectator()) {
			return false;
		}
		int food = p.getFoodData().getFoodLevel();
		if (flee.lowHealth() && food < 20) {
			return true;
		}
		return FoodChooser.shouldEat(food, ctx.cfg().eatAtFood, p.getHealth(), p.getMaxHealth());
	}

	@Override
	public boolean wantsControl(BotContext ctx) {
		if (phase != Phase.SELECT) {
			return true; // finish what we started
		}
		if (ctx.tick() < cooldownUntil) {
			return false;
		}
		if (ctx.tick() < cooldownUntil || !hungry(ctx)) {
			return false;
		}
		if (choose(ctx) == null) {
			if (!noFoodReported && ctx.player().getFoodData().getFoodLevel() <= FoodChooser.STARVING_FOOD) {
				noFoodReported = true;
				ctx.chat().notifyOwners("I am starving and have no safe food!");
			}
			cooldownUntil = ctx.tick() + FAIL_COOLDOWN;
			return false;
		}
		noFoodReported = false;
		// needs our own inventory, with nothing on the cursor (moving food to the hotbar is a click)
		return InventoryUtil.canClick(ctx.player());
	}

	private record Choice(int invIndex, ItemStack stack) {
	}

	private Choice choose(BotContext ctx) {
		var p = ctx.player();
		List<FoodChooser.Candidate> list = new ArrayList<>();
		for (int i = 0; i < InventoryUtil.MAIN_SIZE; i++) {
			add(list, i, InventoryUtil.get(p, i));
		}
		add(list, InventoryUtil.OFFHAND_INDEX, InventoryUtil.get(p, InventoryUtil.OFFHAND_INDEX));
		FoodChooser.Candidate c = FoodChooser.choose(list, p.getFoodData().getFoodLevel(), emergency(ctx));
		return c == null ? null : new Choice(c.slot(), InventoryUtil.get(p, c.slot()));
	}

	private static void add(List<FoodChooser.Candidate> list, int slot, ItemStack s) {
		if (s.isEmpty()) {
			return;
		}
		FoodProperties food = s.get(DataComponents.FOOD);
		if (food != null) {
			list.add(new FoodChooser.Candidate(slot, Ids.of(s), food.nutrition(), food.saturation()));
		}
	}

	@Override
	public void onGainControl(BotContext ctx) {
		phase = Phase.SELECT;
		phaseStart = ctx.tick();
	}

	@Override
	public void tickControl(BotContext ctx) {
		var p = ctx.player();
		switch (phase) {
			case SELECT -> {
				Choice c = choose(ctx);
				if (c == null) {
					cooldownUntil = ctx.tick() + FAIL_COOLDOWN;
					return;
				}
				if (c.invIndex() == InventoryUtil.OFFHAND_INDEX) {
					hand = InteractionHand.OFF_HAND;
				} else {
					hand = InteractionHand.MAIN_HAND;
					int hb = InventoryUtil.select(ctx.mc(), p, c.invIndex());
					if (hb < 0 || p.getMainHandItem().get(DataComponents.FOOD) == null) {
						if (ctx.tick() - phaseStart > SELECT_TIMEOUT) {
							Log.info("could not get food into the hand; retrying later");
							cooldownUntil = ctx.tick() + FAIL_COOLDOWN;
						}
						return; // retry next tick (until the timeout)
					}
				}
				eating = Ids.shortId(Ids.of(p.getItemInHand(hand)));
				foodBefore = p.getFoodData().getFoodLevel();
				ctx.mc().gameMode.useItem(p, hand);
				if (p.isUsingItem()) {
					UseKey.hold(ctx.mc());
					phase = Phase.EATING;
					phaseStart = ctx.tick();
				} else {
					cooldownUntil = ctx.tick() + 40;
				}
			}
			case EATING -> {
				if (!p.isUsingItem()) {
					UseKey.release(ctx.mc());
					phase = Phase.AFTER;
					phaseStart = ctx.tick();
				} else if (ctx.tick() - phaseStart > EAT_TIMEOUT) {
					stopUsing(ctx);
					cooldownUntil = ctx.tick() + FAIL_COOLDOWN;
					phase = Phase.SELECT;
				}
			}
			case AFTER -> {
				// let the server's food update arrive before deciding to eat again
				if (ctx.tick() - phaseStart >= 5) {
					int after = p.getFoodData().getFoodLevel();
					if (after > foodBefore) {
						Log.event(Events.Type.ATE, eating + " food=" + foodBefore + "->" + after);
						ctx.bot().stats().meals++;
					} else {
						Log.info("eating " + eating + " was interrupted or had no effect");
						cooldownUntil = ctx.tick() + 20;
					}
					phase = Phase.SELECT;
				}
			}
		}
	}

	private void stopUsing(BotContext ctx) {
		UseKey.release(ctx.mc());
		if (ctx.player().isUsingItem() && ctx.mc().gameMode != null) {
			ctx.mc().gameMode.releaseUsingItem(ctx.player());
		}
	}

	@Override
	public void onLoseControl(BotContext ctx) {
		if (phase == Phase.EATING) {
			stopUsing(ctx);
		}
		phase = Phase.SELECT;
	}

	@Override
	public void reset() {
		phase = Phase.SELECT;
		cooldownUntil = 0;
		noFoodReported = false;
	}

	@Override
	public String describe() {
		return phase == Phase.EATING ? "eating " + eating : "eat";
	}
}
