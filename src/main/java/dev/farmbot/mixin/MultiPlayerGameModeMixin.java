package dev.farmbot.mixin;

import dev.farmbot.protect.FarmProtection;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.BlockHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Farm protection hard guard ({@link FarmProtection}): every block break and every use-on-block click
 * of this client - FarmBot's modules and Baritone alike go through MultiPlayerGameMode - is checked
 * against the active farm zones and cancelled there. The guard injections are required (require = 1, the
 * config itself is non-fatal) and FarmProtection#guardActive checks at runtime that all five handlers are in
 * MultiPlayerGameMode - farm tasks refuse to start otherwise. Formerly: optional (require = 0) so a mapping
 * change can never crash the game; the guard logic itself never throws.
 */
@Mixin(MultiPlayerGameMode.class)
public abstract class MultiPlayerGameModeMixin {
	@Inject(method = "<init>", at = @At("RETURN"), require = 0)
	private void farmbot$init(CallbackInfo ci) {
		FarmProtection.mixinActive(); // FARMBOT_EVENT PROTECT_MIXIN_ACTIVE (once), proves the guard is installed
	}

	@Inject(method = "startDestroyBlock", at = @At("HEAD"), cancellable = true, require = 1)
	private void farmbot$startDestroy(BlockPos pos, Direction face, CallbackInfoReturnable<Boolean> cir) {
		if (FarmProtection.onBreak(pos)) {
			cir.setReturnValue(false);
		}
	}

	@Inject(method = "continueDestroyBlock", at = @At("HEAD"), cancellable = true, require = 1)
	private void farmbot$continueDestroy(BlockPos pos, Direction face, CallbackInfoReturnable<Boolean> cir) {
		if (FarmProtection.onBreak(pos)) {
			((MultiPlayerGameMode) (Object) this).stopDestroyBlock();
			cir.setReturnValue(false);
		}
	}

	@Inject(method = "destroyBlock", at = @At("HEAD"), cancellable = true, require = 1)
	private void farmbot$destroy(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
		if (FarmProtection.onBreak(pos)) {
			cir.setReturnValue(false);
		}
	}

	@Inject(method = "useItemOn", at = @At("HEAD"), cancellable = true, require = 1)
	private void farmbot$useItemOn(LocalPlayer player, InteractionHand hand, BlockHitResult hit,
			CallbackInfoReturnable<InteractionResult> cir) {
		if (FarmProtection.onUseItemOn(player, hand, hit)) {
			cir.setReturnValue(InteractionResult.FAIL);
		}
	}

	@Inject(method = "useItem", at = @At("HEAD"), cancellable = true, require = 1)
	private void farmbot$useItem(Player player, InteractionHand hand, CallbackInfoReturnable<InteractionResult> cir) {
		if (FarmProtection.onUseItem(player, hand)) {
			cir.setReturnValue(InteractionResult.FAIL);
		}
	}
}
