package dev.farmbot.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FarmBotConfigTest {
	private final List<String> warnings = new ArrayList<>();

	private FarmBotConfig parse(String json) {
		return FarmBotConfig.fromJson(json, warnings::add);
	}

	@Test
	void missingFieldsKeepDefaults() {
		FarmBotConfig c = parse("{\"owners\":[\"Steve\"]}");
		assertEquals(List.of("Steve"), c.owners);
		assertEquals("!fb", c.commandPrefix);
		assertFalse(c.allowConsole);
		assertEquals(1500, c.chatIntervalMs);
		assertNull(c.home);
		assertTrue(warnings.isEmpty());
	}

	@Test
	void badJsonGivesDefaults() {
		for (String bad : new String[] {"", "{", "[1,2]", "null", "garbage", "{\"owners\": }"}) {
			FarmBotConfig c = parse(bad);
			assertNotNull(c);
			assertTrue(c.owners.isEmpty());
		}
		assertFalse(warnings.isEmpty());
	}

	@Test
	void wrongTypesAndRangesFallBackPerField() {
		FarmBotConfig c = parse("{\"owners\":\"Steve\",\"allowConsole\":\"yes\",\"eatAtFood\":99,"
				+ "\"chatIntervalMs\":100,\"defendRadius\":4.5,\"fleeHealth\":[1],\"hudX\":2.5}");
		assertTrue(c.owners.isEmpty());
		assertFalse(c.allowConsole);
		assertEquals(14, c.eatAtFood);
		assertEquals(1500, c.chatIntervalMs, "never faster than 1.5 s");
		assertEquals(4.5, c.defendRadius);
		assertEquals(6.0f, c.fleeHealth);
		assertEquals(4, c.hudX);
		assertTrue(warnings.size() >= 6);
	}

	@Test
	void invalidOwnerNamesDropped() {
		FarmBotConfig c = parse("{\"owners\":[\"Steve\",\"bad name\",5,\"steve\",\"Alex_1\"]}");
		assertEquals(List.of("Steve", "Alex_1"), c.owners);
		assertTrue(c.isOwner("STEVE"));
		assertFalse(c.isOwner("Bob"));
		assertFalse(c.isOwner(null));
	}

	@Test
	void homeParsing() {
		FarmBotConfig c = parse("{\"home\":{\"x\":10,\"y\":64,\"z\":-5,\"dimension\":\"minecraft:the_nether\"}}");
		assertEquals(new Home(10, 64, -5, "minecraft:the_nether"), c.home);
		assertNull(parse("{\"home\":{\"x\":\"a\"}}").home);
		assertNull(parse("{\"home\":5}").home);
		assertEquals("minecraft:overworld", parse("{\"home\":{\"x\":1,\"y\":2,\"z\":3}}").home.dimension());
	}

	@Test
	void resumeHealthMustExceedFleeHealth() {
		FarmBotConfig c = parse("{\"fleeHealth\":10,\"resumeHealth\":8}");
		assertEquals(14f, c.resumeHealth);
	}

	@Test
	void roundTripThroughFile(@TempDir Path dir) throws Exception {
		FarmBotConfig c = new FarmBotConfig();
		c.owners.add("Steve");
		c.allowConsole = true;
		c.home = new Home(1, 70, 2, "minecraft:overworld");
		c.keepItems.add("minecraft:cobblestone");
		Path f = dir.resolve("sub/farmbot.json");
		assertTrue(c.save(f, warnings::add));
		assertTrue(Files.exists(f));
		FarmBotConfig back = FarmBotConfig.load(f, warnings::add);
		assertEquals(c.toJson(), back.toJson());
		assertTrue(warnings.isEmpty(), warnings::toString);
	}

	@Test
	void missingFileGivesDefaults(@TempDir Path dir) {
		FarmBotConfig c = FarmBotConfig.load(dir.resolve("nope.json"), warnings::add);
		assertNotNull(c);
		assertTrue(warnings.isEmpty());
		assertNotNull(FarmBotConfig.load(null, warnings::add));
	}
}
