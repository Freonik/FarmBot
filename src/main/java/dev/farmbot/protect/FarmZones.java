package dev.farmbot.protect;

import dev.farmbot.config.FarmBotConfig;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Farm protection zones come from the CONFIG, not from a running task: the raid spot and raid chest, the mob spot
 * and mob chest are protected whenever they are set - idle, during any other task, during survival actions -
 * until they are unset ({@code setraidspot clear}, {@code setmobspot clear}, ...). {@link #sync} runs every tick
 * and on startup (config load) and re-registers only when something changed.
 */
public final class FarmZones {
	public static final String RAID = "raid";
	public static final String MOBFARM = "mobfarm";

	private static Map<String, List<FarmZone>> last = Map.of();

	private FarmZones() {
	}

	/** The zones the config asks for, by owner (pure). */
	public static Map<String, List<FarmZone>> fromConfig(FarmBotConfig cfg) {
		Map<String, List<FarmZone>> out = new LinkedHashMap<>();
		List<FarmZone> raid = new ArrayList<>();
		var r = cfg.raid;
		if (r.spot != null) {
			raid.add(new FarmZone(RAID, "spot", r.spot.dimension(), r.spot.x(), r.spot.y(), r.spot.z(), r.protectRadius, r.protectRadiusY));
		}
		if (r.chest != null) {
			raid.add(new FarmZone(RAID, "chest", r.chest.dimension(), r.chest.x(), r.chest.y(), r.chest.z(), r.chestProtectRadius,
					Math.max(4, r.chestProtectRadius)));
		}
		out.put(RAID, List.copyOf(raid));
		List<FarmZone> mob = new ArrayList<>();
		var m = cfg.mobfarm;
		if (m.spot != null) {
			mob.add(new FarmZone(MOBFARM, "spot", m.spot.dimension(), m.spot.x(), m.spot.y(), m.spot.z(), m.protectRadius, m.protectHeight));
		}
		if (m.chest != null) {
			mob.add(new FarmZone(MOBFARM, "chest", m.chest.dimension(), m.chest.x(), m.chest.y(), m.chest.z(), m.protectRadius,
					m.protectHeight));
		}
		out.put(MOBFARM, List.copyOf(mob));
		return out;
	}

	/** Registers the config's zones (always alive) and removes unset ones. Never throws. */
	public static synchronized void sync(FarmBotConfig cfg) {
		try {
			Map<String, List<FarmZone>> now = fromConfig(cfg);
			if (now.equals(last)) {
				return;
			}
			for (var e : now.entrySet()) {
				if (e.getValue().equals(last.get(e.getKey()))) {
					continue;
				}
				if (e.getValue().isEmpty()) {
					FarmProtection.clear(e.getKey());
				} else {
					FarmProtection.register(e.getKey(), e.getValue(), () -> true);
					dev.farmbot.core.Log.info("farm protection: " + e.getValue().size() + " " + e.getKey() + " zone(s) active: "
							+ e.getValue().stream().map(FarmZone::describe).toList());
				}
			}
			last = now;
		} catch (RuntimeException | LinkageError e) {
			dev.farmbot.core.Log.error("farm protection: zone sync failed", e);
		}
	}
}
