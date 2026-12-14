package dev.farmbot.xp;

import dev.farmbot.config.FarmBotConfig;
import dev.farmbot.config.Home;
import dev.farmbot.logic.CommandParser;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class XpCommandParserTest {
	@Test
	void otherVerbsAreNotOurs() {
		assertNull(XpCommandParser.parse("mine diamonds 5"));
		assertNull(XpCommandParser.parse("status"));
		assertNull(XpCommandParser.parse(""));
		assertNull(XpCommandParser.parse(null));
		assertNull(XpCommandParser.parse("xpfarm 3"));
	}

	@Test
	void xpWithLevelsAndMode() {
		XpCommandParser.XpCommand c = XpCommandParser.parse("xp 30").command();
		assertEquals(XpCommandParser.Kind.XP, c.kind());
		assertEquals(30, c.levels());
		assertEquals(XpPlanner.Mode.AUTO, c.mode());
		assertEquals("xp 30 auto", c.describe());
		assertEquals(XpPlanner.Mode.ORES, XpCommandParser.parse("XP 5 ores").command().mode());
		assertEquals(XpPlanner.Mode.MOBFARM, XpCommandParser.parse("  xp   7   MobFarm ").command().mode());
		assertEquals(1000, XpCommandParser.parse("xp 1000 auto").command().levels());
	}

	@Test
	void badXpArguments() {
		for (String bad : new String[] {"xp", "xp 0", "xp -3", "xp 1001", "xp ten", "xp 5 fishing", "xp 5 ores extra", "xp 3.5",
				"xp 99999"}) {
			XpCommandParser.Result r = XpCommandParser.parse(bad);
			assertNotNull(r, bad);
			assertFalse(r.ok(), bad);
			assertFalse(r.error().isBlank(), bad);
		}
	}

	@Test
	void setSpot() {
		assertEquals(XpCommandParser.Kind.SET_SPOT, XpCommandParser.parse("setxpspot").command().kind());
		assertEquals(XpCommandParser.Kind.CLEAR_SPOT, XpCommandParser.parse("setxpspot clear").command().kind());
		assertFalse(XpCommandParser.parse("setxpspot 5").ok());
	}

	@Test
	void mainParserDoesNotKnowXpVerbs() {
		// the XP dispatch runs before the main parser; make sure the verbs do not collide
		assertFalse(CommandParser.parse("xp 30").ok());
		assertFalse(CommandParser.parse("setxpspot").ok());
	}

	@Test
	void configSpotRoundTrip() {
		List<String> warnings = new ArrayList<>();
		FarmBotConfig c = FarmBotConfig.fromJson("{}", warnings::add);
		assertNotNull(c.xp);
		assertNull(c.xp.spot);
		c.xp.spot = new Home(10, 64, -3, "minecraft:the_nether");
		FarmBotConfig back = FarmBotConfig.fromJson(c.toJson(), warnings::add);
		assertEquals(new Home(10, 64, -3, "minecraft:the_nether"), back.xp.spot);
		assertTrue(warnings.isEmpty(), warnings.toString());
	}

	@Test
	void invalidXpConfigKeepsDefaults() {
		List<String> warnings = new ArrayList<>();
		assertNull(FarmBotConfig.fromJson("{\"xp\":5}", warnings::add).xp.spot);
		assertNull(FarmBotConfig.fromJson("{\"xp\":{\"spot\":{\"x\":1}}}", warnings::add).xp.spot);
		assertNull(FarmBotConfig.fromJson("{\"xp\":{\"spot\":{\"x\":1,\"y\":2,\"z\":3e9,\"dimension\":\"minecraft:overworld\"}}}",
				warnings::add).xp.spot);
		assertEquals(3, warnings.size(), warnings.toString());
		assertNull(FarmBotConfig.fromJson("{\"xp\":{\"spot\":null}}", warnings::add).xp.spot);
		assertEquals(3, warnings.size(), "null spot is not an error");
	}
}
