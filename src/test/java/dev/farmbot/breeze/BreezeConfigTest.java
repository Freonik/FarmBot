package dev.farmbot.breeze;

import dev.farmbot.config.FarmBotConfig;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BreezeConfigTest {
	@Test
	void defaults() {
		List<String> w = new ArrayList<>();
		FarmBotConfig c = FarmBotConfig.fromJson("{}", w::add);
		assertNotNull(c.breeze);
		assertNull(c.breeze.spot);
		assertFalse(c.breeze.waitForCooldown);
		assertTrue(c.breeze.depositAtEnd);
		assertEquals(14, c.breeze.minHealthToEngage);
		assertEquals(0, c.breeze.maxDeaths);
		assertEquals(30, c.breeze.timeLimitMinutes);
		assertEquals(10, c.breeze.minArmor);
		assertTrue(w.isEmpty(), w.toString());
	}

	@Test
	void roundTrip() {
		FarmBotConfig c = new FarmBotConfig();
		c.breeze.spot = new BreezeConfig.Spot(-100, -20, 300, "minecraft:overworld");
		c.breeze.waitForCooldown = true;
		c.breeze.maxDeaths = 2;
		List<String> w = new ArrayList<>();
		FarmBotConfig back = FarmBotConfig.fromJson(c.toJson(), w::add);
		assertEquals(c.breeze.spot, back.breeze.spot);
		assertTrue(back.breeze.waitForCooldown);
		assertEquals(2, back.breeze.maxDeaths);
		assertTrue(w.isEmpty(), w.toString());
	}

	@Test
	void badValuesFallBackPerField() {
		List<String> w = new ArrayList<>();
		FarmBotConfig c = FarmBotConfig.fromJson("{\"breeze\":{\"minHealthToEngage\":50,\"maxDeaths\":-1,\"waitForCooldown\":\"yes\","
				+ "\"timeLimitMinutes\":2.5,\"spot\":{\"x\":1,\"y\":2}}}", w::add);
		assertEquals(14, c.breeze.minHealthToEngage);
		assertEquals(0, c.breeze.maxDeaths);
		assertFalse(c.breeze.waitForCooldown);
		assertEquals(30, c.breeze.timeLimitMinutes);
		assertNull(c.breeze.spot);
		assertEquals(5, w.size(), w.toString());
		List<String> w2 = new ArrayList<>();
		assertNotNull(FarmBotConfig.fromJson("{\"breeze\":[1]}", w2::add).breeze);
		assertEquals(1, w2.size());
	}
}
