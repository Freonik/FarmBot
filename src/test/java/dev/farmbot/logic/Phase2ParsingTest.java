package dev.farmbot.logic;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class Phase2ParsingTest {
	private static BotCommand ok(String s) {
		CommandParser.Result r = CommandParser.parse(s);
		assertTrue(r.ok(), () -> s + ": " + r.error());
		return r.command();
	}

	private static void err(String s) {
		assertFalse(CommandParser.parse(s).ok(), s);
	}

	@Test
	void newCommands() {
		assertEquals(0, ok("setfield").count());
		assertEquals(8, ok("setfield 8").count());
		err("setfield 0");
		err("setfield 65");
		assertEquals(BotCommand.Type.SETPEN, ok("setpen 5").type());
		assertEquals(1, ok("farm").count());
		assertEquals(3, ok("farm 3").count());
		err("farm 1001");
		assertEquals("all", ok("animals").target());
		assertEquals("cow", ok("animals cows").target());
		assertEquals("sheep", ok("animals sheep").target());
		err("animals horse");
		assertEquals(CommandParser.DEFAULT_WEB_COUNT, ok("webs").count());
		assertEquals(5, ok("webs 5").count());
		BotCommand g = ok("give diamond 3");
		assertEquals("diamond", g.target());
		assertEquals(3, g.count());
		assertEquals(0, ok("give all").count());
		err("give");
		err("give dia$ 3");
		assertEquals("give diamond 3", g.describe());
	}

	@Test
	void mineModes() {
		BotCommand c = ok("mine diamonds 5 caves");
		assertEquals(5, c.count());
		assertEquals("caves", c.mode());
		BotCommand d = ok("mine iron strip");
		assertEquals("strip", d.mode());
		assertEquals(CommandParser.DEFAULT_MINE_COUNT, d.count());
		assertEquals("auto", ok("mine coal AUTO 3").mode());
		assertEquals(3, ok("mine coal AUTO 3").count());
		assertEquals("", ok("mine coal 3").mode());
		err("mine iron caves caves");
		err("mine iron 3 4");
		err("mine iron 3 caves x");
		assertEquals("mine diamonds 5 caves", c.describe());
		assertEquals(c, ok(c.describe()));
	}

	@Test
	void pluginWhispers() {
		for (String line : new String[] {"[Freonik -> ja] !fb status", "[Freonik -> me] !fb status", "Freonik -> ty: !fb status",
				"Freonik -> me: !fb status"}) {
			InboundMessage m = ChatLineParser.parse(line);
			assertNotNull(m, line);
			assertEquals("Freonik", m.sender());
			assertEquals(InboundMessage.Kind.WHISPER, m.kind(), line);
			assertEquals("!fb status", m.body(), line);
		}
	}

	@Test
	void boxes() {
		Box b = Box.fromCorners(10, 64, -5, 0, 66, 5, 2, "minecraft:overworld");
		assertEquals(new Box(0, 62, -5, 10, 68, 5, "minecraft:overworld"), b);
		assertTrue(b.contains(0, 62, 5));
		assertFalse(b.contains(11, 64, 0));
		assertTrue(b.reasonable());
		Box a = Box.around(0, 64, 0, 3, 2, "minecraft:overworld");
		assertTrue(a.containsXZ(3, -3));
		assertFalse(a.containsXZ(4, 0));
		assertFalse(Box.around(0, 0, 0, 100, 2, "d").reasonable());
		assertThrows(IllegalArgumentException.class, () -> new Box(1, 0, 0, 0, 0, 0, "d"));
	}

	@Test
	void crops() {
		assertEquals("minecraft:wheat_seeds", CropRules.seedFor("minecraft:wheat"));
		assertEquals("minecraft:carrot", CropRules.seedFor("minecraft:carrots"));
		assertEquals("minecraft:potato", CropRules.seedFor("minecraft:potatoes"));
		assertEquals("minecraft:beetroot_seeds", CropRules.seedFor("minecraft:beetroots"));
		assertNull(CropRules.seedFor("minecraft:melon"));
	}

	@Test
	void keepOnePerGroup() {
		var stacks = List.of(new DepositPolicy.Stack(1, "minecraft:carrot", 10), new DepositPolicy.Stack(2, "minecraft:carrot", 64),
				new DepositPolicy.Stack(3, "minecraft:wheat_seeds", 5), new DepositPolicy.Stack(4, "minecraft:cobblestone", 64));
		var keep = DepositPolicy.keepOneStackPerGroup(stacks, List.of(List.of("minecraft:carrot"), List.of("minecraft:wheat_seeds"),
				List.of("minecraft:cobblestone", "minecraft:dirt"), List.of("minecraft:potato")));
		assertEquals(Set.of(2, 3, 4), keep);
		assertFalse(DepositPolicy.keep("minecraft:carrot", true, List.of()), "produce food is deposited");
		assertTrue(DepositPolicy.keep("minecraft:bread", true, List.of()));
	}
}
