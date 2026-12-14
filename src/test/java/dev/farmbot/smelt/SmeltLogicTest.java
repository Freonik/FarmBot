package dev.farmbot.smelt;

import com.google.gson.JsonParser;
import dev.farmbot.config.FarmBotConfig;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static dev.farmbot.smelt.SmeltRules.Kind.BLAST_FURNACE;
import static dev.farmbot.smelt.SmeltRules.Kind.FURNACE;
import static dev.farmbot.smelt.SmeltRules.Kind.SMOKER;
import static org.junit.jupiter.api.Assertions.*;

class SmeltLogicTest {
	private static final String IRON = "minecraft:raw_iron";
	private static final String GOLD = "minecraft:raw_gold";
	private static final String BEEF = "minecraft:beef";
	private static final String SAND = "minecraft:sand";

	private static Map<String, Integer> items(Object... kv) {
		Map<String, Integer> m = new LinkedHashMap<>();
		for (int i = 0; i < kv.length; i += 2) {
			m.put((String) kv[i], (Integer) kv[i + 1]);
		}
		return m;
	}

	private static List<SmeltPlanner.Furnace> furnaces(SmeltRules.Kind... kinds) {
		List<SmeltPlanner.Furnace> out = new ArrayList<>();
		for (int i = 0; i < kinds.length; i++) {
			out.add(new SmeltPlanner.Furnace(i, kinds[i]));
		}
		return out;
	}

	// ---------------------------------------------------------------- which furnace smelts what

	@Test
	void furnaceKinds() {
		assertTrue(SmeltRules.canSmelt(FURNACE, IRON));
		assertTrue(SmeltRules.canSmelt(BLAST_FURNACE, IRON));
		assertFalse(SmeltRules.canSmelt(SMOKER, IRON));
		assertTrue(SmeltRules.canSmelt(BLAST_FURNACE, "minecraft:deepslate_gold_ore"));
		assertTrue(SmeltRules.canSmelt(SMOKER, BEEF));
		assertTrue(SmeltRules.canSmelt(SMOKER, "kelp"));
		assertTrue(SmeltRules.canSmelt(FURNACE, "minecraft:potato"));
		assertFalse(SmeltRules.canSmelt(BLAST_FURNACE, BEEF));
		assertTrue(SmeltRules.canSmelt(FURNACE, SAND));
		assertFalse(SmeltRules.canSmelt(BLAST_FURNACE, SAND));
		assertFalse(SmeltRules.canSmelt(SMOKER, "minecraft:cobblestone"));
		assertFalse(SmeltRules.canSmelt(FURNACE, "minecraft:dirt"));
		assertFalse(SmeltRules.canSmelt(FURNACE, "othermod:raw_iron"));
		assertEquals(List.of(BLAST_FURNACE, FURNACE), SmeltRules.preferredKinds(GOLD));
		assertEquals(List.of(SMOKER, FURNACE), SmeltRules.preferredKinds("minecraft:salmon"));
		assertEquals(List.of(FURNACE), SmeltRules.preferredKinds(SAND));
		assertEquals("minecraft:iron_ingot", SmeltRules.output(IRON));
		assertEquals(200, FURNACE.ticksPerItem);
		assertEquals(100, BLAST_FURNACE.ticksPerItem);
		assertEquals(100, SMOKER.ticksPerItem);
	}

	@Test
	void defaultSetIsRawOresAndFood() {
		List<String> d = SmeltRules.defaultItems();
		assertTrue(d.containsAll(List.of(IRON, GOLD, "minecraft:raw_copper", "minecraft:iron_ore", "minecraft:gold_ore",
				BEEF, "minecraft:porkchop", "minecraft:chicken", "minecraft:mutton", "minecraft:cod", "minecraft:salmon",
				"minecraft:potato", "minecraft:kelp")));
		assertFalse(d.contains(SAND));
		assertFalse(d.contains("minecraft:cobblestone"));
		assertFalse(d.contains("minecraft:ancient_debris"));
	}

	@Test
	void resolveWords() {
		List<String> d = SmeltRules.defaultItems();
		assertEquals(d, SmeltRules.resolve("all", d));
		assertEquals(List.of(IRON, "minecraft:iron_ore", "minecraft:deepslate_iron_ore"), SmeltRules.resolve("iron", d));
		assertEquals(List.of(SAND, "minecraft:red_sand"), SmeltRules.resolve("glass", d));
		assertEquals(List.of(IRON), SmeltRules.resolve("minecraft:raw_iron", d));
		assertEquals(List.of("minecraft:cobblestone"), SmeltRules.resolve("cobblestone", d));
		assertEquals(List.of(BEEF), SmeltRules.resolve("cooked_beef", d));
		assertTrue(SmeltRules.resolve("food", d).contains("minecraft:kelp"));
		assertFalse(SmeltRules.resolve("ores", d).contains(BEEF));
		assertTrue(SmeltRules.resolve("diamond", d).isEmpty());
		assertTrue(SmeltRules.resolve("mod:thing", d).isEmpty());
		// the configured default set only keeps smeltable entries
		assertEquals(List.of(BEEF), SmeltRules.resolve("all", List.of("beef", "minecraft:dirt")));
	}

	// ---------------------------------------------------------------- fuel

	@Test
	void fuelPatternsAndPreference() {
		assertEquals(List.of("minecraft:coal", "minecraft:charcoal"), SmeltConfig.defaultFuel(), "wood fuel is opt-in");
		assertEquals(-1, FuelRules.preference(SmeltConfig.defaultFuel(), "minecraft:oak_planks"));
		List<String> pref = List.of("minecraft:coal", "minecraft:charcoal", "*_planks", "*_log", "*_wood");
		assertEquals(0, FuelRules.preference(pref, "minecraft:coal"));
		assertEquals(1, FuelRules.preference(pref, "minecraft:charcoal"));
		assertEquals(2, FuelRules.preference(pref, "minecraft:spruce_planks"));
		assertEquals(3, FuelRules.preference(pref, "minecraft:stripped_birch_log"));
		assertEquals(4, FuelRules.preference(pref, "minecraft:oak_wood"));
		assertEquals(-1, FuelRules.preference(pref, "minecraft:coal_block"));
		assertEquals(-1, FuelRules.preference(pref, "minecraft:stick"));
		assertTrue(FuelRules.matches("coal", "minecraft:coal"));
		assertTrue(FuelRules.matches("minecraft:coal", "coal"));
		assertFalse(FuelRules.matches("coal", "minecraft:charcoal"));
		assertTrue(FuelRules.matches("oak_*", "minecraft:oak_log"));
		assertFalse(FuelRules.matches("*_planks", "othermod:ruby_planks"));
		assertTrue(FuelRules.matches("othermod:fuel", "othermod:fuel"));
		assertTrue(FuelRules.validPattern("*_planks"));
		assertTrue(FuelRules.validPattern("minecraft:*_log"));
		assertFalse(FuelRules.validPattern("*"));
		assertFalse(FuelRules.validPattern("bad name"));
	}

	@Test
	void neverBurnt() {
		assertTrue(FuelRules.forbidden("minecraft:wooden_pickaxe", true));
		assertTrue(FuelRules.forbidden("minecraft:wooden_sword", true));
		assertTrue(FuelRules.forbidden("minecraft:chest", false));
		assertTrue(FuelRules.forbidden("minecraft:trapped_chest", false));
		assertTrue(FuelRules.forbidden("minecraft:barrel", false));
		assertTrue(FuelRules.forbidden("minecraft:lava_bucket", false));
		assertTrue(FuelRules.forbidden("minecraft:oak_sapling", false));
		assertFalse(FuelRules.forbidden("minecraft:oak_planks", false));
		assertFalse(FuelRules.forbidden("minecraft:coal", false));
	}

	@Test
	void burnTimes() {
		// 26.4 data: data/minecraft/context_int_provider/cooking/time_*.json ("left" = normal furnace ticks)
		assertEquals(1600, FuelRules.ticksForProvider("minecraft:cooking/time_coal"));
		assertEquals(16000, FuelRules.ticksForProvider("cooking/time_coal_block"));
		assertEquals(300, FuelRules.ticksForProvider("time_wood_blocks"));
		assertEquals(150, FuelRules.ticksForProvider("cooking/time_wood_slabs"));
		assertEquals(0, FuelRules.ticksForProvider("cooking/unknown"));
		assertEquals(1600, FuelRules.standardTicks("minecraft:coal"));
		assertEquals(1600, FuelRules.standardTicks("charcoal"));
		assertEquals(300, FuelRules.standardTicks("minecraft:oak_planks"));
		assertEquals(300, FuelRules.standardTicks("minecraft:stripped_cherry_log"));
		assertEquals(0, FuelRules.standardTicks("minecraft:crimson_planks"));
		assertEquals(0, FuelRules.standardTicks("minecraft:stripped_warped_stem"));
		assertEquals(150, FuelRules.standardTicks("minecraft:oak_slab"));
		assertEquals(0, FuelRules.standardTicks("minecraft:stone_slab"));
		assertEquals(100, FuelRules.standardTicks("minecraft:stick"));
		assertEquals(0, FuelRules.standardTicks("minecraft:cobblestone"));
	}

	@Test
	void fuelAmounts() {
		assertEquals(1, FuelRules.fuelNeeded(8, 1600)); // coal = 8 items
		assertEquals(2, FuelRules.fuelNeeded(9, 1600));
		assertEquals(2, FuelRules.fuelNeeded(3, 300)); // planks/logs = 1.5 items
		assertEquals(43, FuelRules.fuelNeeded(64, 300));
		assertEquals(0, FuelRules.fuelNeeded(0, 1600));
		assertEquals(8, FuelRules.itemsSmelted(1, 1600));
		assertEquals(3, FuelRules.itemsSmelted(2, 300));
		assertEquals(0, FuelRules.itemsSmelted(1, 100)); // a stick smelts half an item
		assertEquals(80, FuelRules.itemsSmelted(1, 16000));
	}

	@Test
	void keepItemsLastStackIsNeverBurnt() {
		assertEquals(10, FuelRules.usable(74, 64, true));
		assertEquals(74, FuelRules.usable(74, 64, false));
		assertEquals(0, FuelRules.usable(30, 30, true));
		assertEquals(0, FuelRules.usable(0, 0, false));
	}

	// ---------------------------------------------------------------- batch planning

	@Test
	void prefersBlastFurnaceAndSmokerAndSpreadsOverFurnaces() {
		List<SmeltPlanner.Load> loads = SmeltPlanner.plan(furnaces(FURNACE, BLAST_FURNACE, SMOKER), items(IRON, 30, BEEF, 20));
		assertEquals(List.of(
				new SmeltPlanner.Load(0, FURNACE, IRON, 10),
				new SmeltPlanner.Load(1, BLAST_FURNACE, IRON, 20),
				new SmeltPlanner.Load(2, SMOKER, BEEF, 20)), loads);
		// both iron furnaces finish at the same time (20 x 5 s = 10 x 10 s)
		assertEquals(loads.get(0).ticks(), loads.get(1).ticks());
	}

	@Test
	void evenSplitOverEqualFurnaces() {
		List<SmeltPlanner.Load> loads = SmeltPlanner.plan(furnaces(FURNACE, FURNACE, FURNACE), items(GOLD, 31));
		assertEquals(3, loads.size());
		assertEquals(31, loads.stream().mapToInt(SmeltPlanner.Load::count).sum());
		for (SmeltPlanner.Load l : loads) {
			assertTrue(l.count() == 10 || l.count() == 11, "count " + l.count());
		}
	}

	@Test
	void slotCapacityAndLeftovers() {
		List<SmeltPlanner.Load> loads = SmeltPlanner.plan(furnaces(FURNACE, FURNACE), items(IRON, 200));
		assertEquals(List.of(new SmeltPlanner.Load(0, FURNACE, IRON, 64), new SmeltPlanner.Load(1, FURNACE, IRON, 64)), loads);
	}

	@Test
	void incompatibleFurnacesAreNotUsed() {
		assertTrue(SmeltPlanner.plan(furnaces(SMOKER), items(IRON, 10)).isEmpty());
		assertTrue(SmeltPlanner.plan(furnaces(BLAST_FURNACE), items(SAND, 10)).isEmpty());
		assertEquals(List.of(new SmeltPlanner.Load(1, FURNACE, SAND, 5)),
				SmeltPlanner.plan(furnaces(BLAST_FURNACE, FURNACE), items(SAND, 5)));
		assertTrue(SmeltPlanner.plan(List.of(), items(IRON, 5)).isEmpty());
		assertTrue(SmeltPlanner.plan(furnaces(FURNACE), items(IRON, 0)).isEmpty());
	}

	@Test
	void moreTypesThanFurnacesTakesTheLargestFirst() {
		assertEquals(List.of(new SmeltPlanner.Load(0, FURNACE, SAND, 10)),
				SmeltPlanner.plan(furnaces(FURNACE), items(IRON, 5, SAND, 10)));
		// one furnace per type, the free blast furnace goes to the ore
		List<SmeltPlanner.Load> loads = SmeltPlanner.plan(furnaces(FURNACE, FURNACE, BLAST_FURNACE), items(BEEF, 8, IRON, 8));
		assertEquals(3, loads.size());
		assertEquals(8, loads.stream().filter(l -> l.item().equals(BEEF)).mapToInt(SmeltPlanner.Load::count).sum());
		assertEquals(8, loads.stream().filter(l -> l.item().equals(IRON)).mapToInt(SmeltPlanner.Load::count).sum());
		assertTrue(loads.stream().anyMatch(l -> l.item().equals(IRON) && l.kind() == BLAST_FURNACE));
	}

	@Test
	void singleItemUsesTheFastestFurnace() {
		assertEquals(List.of(new SmeltPlanner.Load(1, BLAST_FURNACE, IRON, 1)),
				SmeltPlanner.plan(furnaces(FURNACE, BLAST_FURNACE), items(IRON, 1)));
	}

	@Test
	void fuelPerLoad() {
		List<SmeltPlanner.Load> loads = List.of(new SmeltPlanner.Load(0, FURNACE, IRON, 10), new SmeltPlanner.Load(1, BLAST_FURNACE, IRON, 20));
		List<SmeltPlanner.FueledLoad> f = SmeltPlanner.assignFuel(loads, List.of(
				new SmeltPlanner.FuelStock("minecraft:coal", 1600, 3), new SmeltPlanner.FuelStock("minecraft:oak_planks", 300, 64)));
		// the bigger load gets the preferred coal (3 x 8 >= 20), the other one planks (7 x 1.5 >= 10)
		assertEquals(new SmeltPlanner.FueledLoad(loads.get(0), "minecraft:oak_planks", 7), f.get(0));
		assertEquals(new SmeltPlanner.FueledLoad(loads.get(1), "minecraft:coal", 3), f.get(1));
	}

	@Test
	void notEnoughFuelShrinksTheLoad() {
		List<SmeltPlanner.FueledLoad> f = SmeltPlanner.assignFuel(List.of(new SmeltPlanner.Load(0, FURNACE, IRON, 64)),
				List.of(new SmeltPlanner.FuelStock("minecraft:coal", 1600, 2)));
		assertEquals(new SmeltPlanner.FueledLoad(new SmeltPlanner.Load(0, FURNACE, IRON, 16), "minecraft:coal", 2), f.get(0));
		// a fuel slot holds 64: 64 sticks smelt 32 items
		f = SmeltPlanner.assignFuel(List.of(new SmeltPlanner.Load(0, FURNACE, IRON, 64)),
				List.of(new SmeltPlanner.FuelStock("minecraft:stick", 100, 200)));
		assertEquals(new SmeltPlanner.FueledLoad(new SmeltPlanner.Load(0, FURNACE, IRON, 32), "minecraft:stick", 64), f.get(0));
		f = SmeltPlanner.assignFuel(List.of(new SmeltPlanner.Load(0, FURNACE, IRON, 5)), List.of());
		assertEquals(0, f.get(0).load().count());
		assertEquals(0, f.get(0).fuelCount());
	}

	@Test
	void adaptToRealFurnaceContents() {
		// empty furnace: 20 iron need 3 coal
		assertEquals(new SmeltPlanner.Addition(20, 3, ""), SmeltPlanner.adapt(IRON, 20, "", 0, "minecraft:coal", 1600,
				"", 0, 0, 30, 5, 64));
		// someone else's input: leave it alone
		SmeltPlanner.Addition busy = SmeltPlanner.adapt(IRON, 20, SAND, 5, "minecraft:coal", 1600, "", 0, 0, 30, 5, 64);
		assertEquals(0, busy.input());
		assertEquals(0, busy.fuel());
		// 10 iron already inside and one coal: top up to 30 items with 3 more coal (4 x 8 >= 30)
		assertEquals(new SmeltPlanner.Addition(20, 3, ""), SmeltPlanner.adapt(IRON, 30, IRON, 10, "minecraft:coal", 1600,
				"minecraft:coal", 1, 1600, 30, 5, 64));
		// another fuel in the slot (2 planks = 3 items): cannot add ours, load only what it covers
		assertEquals(new SmeltPlanner.Addition(3, 0, ""), SmeltPlanner.adapt(IRON, 20, "", 0, "minecraft:coal", 1600,
				"minecraft:oak_planks", 2, 300, 30, 5, 64));
		// only one coal: 8 items
		assertEquals(new SmeltPlanner.Addition(8, 1, ""), SmeltPlanner.adapt(IRON, 20, "", 0, "minecraft:coal", 1600,
				"", 0, 0, 30, 1, 64));
		// input slot nearly full
		assertEquals(new SmeltPlanner.Addition(4, 1, ""), SmeltPlanner.adapt(IRON, 64, IRON, 60, "minecraft:coal", 1600,
				"minecraft:coal", 7, 1600, 30, 5, 64));
		// fewer items in the inventory than planned
		assertEquals(new SmeltPlanner.Addition(5, 1, ""), SmeltPlanner.adapt(IRON, 20, "", 0, "minecraft:coal", 1600,
				"", 0, 0, 5, 5, 64));
		// no fuel at all
		SmeltPlanner.Addition none = SmeltPlanner.adapt(IRON, 20, "", 0, "minecraft:coal", 0, "", 0, 0, 30, 0, 64);
		assertEquals(0, none.input());
		assertEquals("not enough fuel", none.reason());
	}

	// ---------------------------------------------------------------- command + config

	@Test
	void parseCommand() {
		List<String> d = SmeltRules.defaultItems();
		assertNull(SmeltParser.parse("mine iron", d));
		assertTrue(SmeltParser.isSmelt("SMELT all"));
		assertFalse(SmeltParser.isSmelt("smelter"));
		SmeltParser.Result r = SmeltParser.parse("smelt", d);
		assertTrue(r.ok());
		assertEquals("all", r.request().label());
		assertEquals(0, r.request().count());
		assertEquals(d, r.request().items());
		assertEquals("smelt all", r.request().describe());
		r = SmeltParser.parse("smelt 10", d);
		assertEquals(10, r.request().count());
		assertEquals("all", r.request().label());
		r = SmeltParser.parse("smelt raw_iron 5", d);
		assertEquals(List.of(IRON), r.request().items());
		assertEquals("smelt raw_iron 5", r.request().describe());
		r = SmeltParser.parse("smelt minecraft:sand", d);
		assertEquals(List.of(SAND), r.request().items());
		assertEquals("sand", r.request().label());
		assertFalse(SmeltParser.parse("smelt diamond", d).ok());
		assertFalse(SmeltParser.parse("smelt raw_iron x", d).ok());
		assertFalse(SmeltParser.parse("smelt raw_iron 0", d).ok());
		assertFalse(SmeltParser.parse("smelt a b c", d).ok());
		assertFalse(SmeltParser.parse("smelt", List.of()).ok());
	}

	@Test
	void configDefaultsAndValidation() {
		List<String> warn = new ArrayList<>();
		SmeltConfig c = SmeltConfig.fromJson(null, warn::add);
		assertTrue(c.autoAfterDeposit);
		assertFalse(c.placeFurnace);
		assertEquals(8, c.maxFurnaces);
		assertEquals(SmeltConfig.defaultFuel(), c.fuel);
		assertEquals(SmeltRules.defaultItems(), c.items);
		assertTrue(warn.isEmpty());

		c = SmeltConfig.fromJson(JsonParser.parseString("{\"autoAfterDeposit\":false,\"placeFurnace\":true,\"maxFurnaces\":3,"
				+ "\"fuel\":[\"Coal\",\"*_planks\",\"bad name\"],\"items\":[\"minecraft:raw_iron\",\"dirt\"]}"), warn::add);
		assertFalse(c.autoAfterDeposit);
		assertTrue(c.placeFurnace);
		assertEquals(3, c.maxFurnaces);
		assertEquals(List.of("coal", "*_planks"), c.fuel);
		assertEquals(List.of(IRON), c.items);
		assertEquals(2, warn.size());

		warn.clear();
		c = SmeltConfig.fromJson(JsonParser.parseString("{\"maxFurnaces\":99,\"autoAfterDeposit\":\"yes\"}"), warn::add);
		assertEquals(8, c.maxFurnaces);
		assertTrue(c.autoAfterDeposit);
		assertEquals(2, warn.size());
		warn.clear();
		SmeltConfig.fromJson(JsonParser.parseString("[1]"), warn::add);
		assertEquals(1, warn.size());
	}

	@Test
	void configRoundTripInsideFarmBotConfig() {
		List<String> warn = new ArrayList<>();
		FarmBotConfig c = FarmBotConfig.fromJson("{\"owners\":[\"Freonik\"],\"smelt\":{\"placeFurnace\":true,\"maxFurnaces\":2}}", warn::add);
		assertTrue(warn.isEmpty(), warn.toString());
		assertTrue(c.smelt.placeFurnace);
		assertEquals(2, c.smelt.maxFurnaces);
		FarmBotConfig back = FarmBotConfig.fromJson(c.toJson(), warn::add);
		assertTrue(warn.isEmpty(), warn.toString());
		assertEquals(c.toJson(), back.toJson());
		assertTrue(back.smelt.placeFurnace);
		assertEquals(SmeltConfig.defaultFuel(), back.smelt.fuel);
	}

	@Test
	void eventFormat() {
		assertEquals("FARMBOT_EVENT SMELT_LOADED pos=1,2,3", SmeltEvents.format(SmeltEvents.Type.SMELT_LOADED, "pos=1,2,3"));
		assertEquals("FARMBOT_EVENT SMELT_DONE", SmeltEvents.format(SmeltEvents.Type.SMELT_DONE, null));
	}
}
