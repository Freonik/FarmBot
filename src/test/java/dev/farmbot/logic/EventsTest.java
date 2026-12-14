package dev.farmbot.logic;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class EventsTest {
	@Test
	void format() {
		assertEquals("FARMBOT_EVENT TASK_DONE mine diamonds 3 collected=3",
				Events.format(Events.Type.TASK_DONE, "mine diamonds 3 collected=3"));
		assertEquals("FARMBOT_EVENT DIED", Events.format(Events.Type.DIED, null));
		assertEquals("FARMBOT_EVENT ATE a b", Events.format(Events.Type.ATE, "a\nb"));
	}
}
