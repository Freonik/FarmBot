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
		FarmBotConfig c = parse("{\"owners\":[\"Freonik\"]}");
		assertEquals(List.of("Freonik"), c.owners);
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
			assertEquals(List.of("Freonik"), c.owners);
		}
		assertFalse(warnings.isEmpty());
	}

	@Test
	void wrongTypesAndRangesFallBackPerField() {
		FarmBotConfig c = parse("{\"owners\":\"Steve\",\"allowConsole\":\"yes\",\"eatAtFood\":99,"
				+ "\"chatIntervalMs\":100,\"defendRadius\":4.5,\"fleeHealth\":[1],\"hudX\":2.5}");
		assertEquals(List.of("Freonik"), c.owners);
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
		assertFalse(c.isOwner("STEVE"), "only the compiled-in owner can ever be an owner");
		assertFalse(c.isOwner("Freonik"), "a list without Freonik narrows to nobody");
		assertFalse(c.isOwner(null));
		assertTrue(parse("{\"owners\":[\"freonik\",\"Steve\"]}").isOwner("FREONIK"));
		assertFalse(parse("{\"owners\":[\"freonik\",\"Steve\"]}").isOwner("Steve"));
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
		c.field = new dev.farmbot.logic.Box(0, 60, 0, 10, 66, 10, "minecraft:overworld");
		c.keepAnimals = 6;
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

	@Test
	void newFieldsRoundTrip() {
		FarmBotConfig c = parse("{\"owners\":[\"Freonik\"]}");
		c.dropJunk = false;
		c.useShulkers = false;
		c.ownerMessages = "off";
		c.worldSeed = "-42";
		FarmBotConfig d = parse(c.toJson());
		assertFalse(d.dropJunk);
		assertFalse(d.useShulkers);
		assertEquals("off", d.ownerMessages);
		assertEquals("-42", d.worldSeed);
		assertEquals("all", parse("{\"ownerMessages\":\"nope\"}").ownerMessages);
	}
}
