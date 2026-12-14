package dev.farmbot.logic;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ChatLineParserTest {
	@Test
	void publicChat() {
		InboundMessage m = ChatLineParser.parse("<Steve> !fb mine diamonds 3");
		assertNotNull(m);
		assertEquals("Steve", m.sender());
		assertEquals("!fb mine diamonds 3", m.body());
		assertEquals(InboundMessage.Kind.PUBLIC, m.kind());
	}

	@Test
	void vanillaWhisper() {
		InboundMessage m = ChatLineParser.parse("Alex_2 whispers to you: !fb stop");
		assertEquals("Alex_2", m.sender());
		assertEquals("!fb stop", m.body());
		assertEquals(InboundMessage.Kind.WHISPER, m.kind());
	}

	@Test
	void essentialsWhisper() {
		InboundMessage m = ChatLineParser.parse("[Alex -> me] !fb status");
		assertEquals("Alex", m.sender());
		assertEquals(InboundMessage.Kind.WHISPER, m.kind());
		assertEquals(InboundMessage.Kind.WHISPER, ChatLineParser.parse("[Alex -> You] hi").kind());
	}

	@Test
	void console() {
		InboundMessage say = ChatLineParser.parse("[Server] !fb sethome");
		assertEquals(InboundMessage.Kind.CONSOLE_PUBLIC, say.kind(), "public /say is not a console command");
		assertEquals("!fb sethome", say.body());
		assertEquals(InboundMessage.Kind.CONSOLE_PUBLIC, ChatLineParser.parse("[Rcon] !fb stop").kind());
		assertEquals(InboundMessage.Kind.CONSOLE, ChatLineParser.parse("Server whispers to you: !fb stop").kind());
	}

	@Test
	void formattingCodesStripped() {
		InboundMessage m = ChatLineParser.parse("§e<Steve>§r !fb home");
		assertNotNull(m);
		assertEquals("Steve", m.sender());
	}

	@Test
	void anchoredSoNestedSpoofIsAttributedToRealSender() {
		InboundMessage m = ChatLineParser.parse("<Mallory> <Owner> !fb stop");
		assertEquals("Mallory", m.sender());
		assertEquals("<Owner> !fb stop", m.body());
	}

	@Test
	void unrecognised() {
		assertNull(ChatLineParser.parse("Steve joined the game"));
		assertNull(ChatLineParser.parse("* Steve waves"));
		assertNull(ChatLineParser.parse(null));
		assertNull(ChatLineParser.parse("<this_name_is_far_too_long> hi"));
	}

	@Test
	void stripPrefix() {
		assertEquals("mine iron 3", ChatLineParser.stripPrefix("!fb mine iron 3", "!fb"));
		assertEquals("stop", ChatLineParser.stripPrefix("  !FB   stop ", "!fb"));
		assertEquals("", ChatLineParser.stripPrefix("!fb", "!fb"));
		assertNull(ChatLineParser.stripPrefix("!fbx stop", "!fb"));
		assertNull(ChatLineParser.stripPrefix("hello !fb stop", "!fb"));
		assertNull(ChatLineParser.stripPrefix(null, "!fb"));
		assertNull(ChatLineParser.stripPrefix("!fb stop", ""));
	}
}
