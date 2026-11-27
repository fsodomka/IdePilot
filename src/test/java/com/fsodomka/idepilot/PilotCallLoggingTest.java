package com.fsodomka.idepilot;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PilotCallLoggingTest {
	@Test
	public void rejectedDetailsNameTheReasonButNeverTheToken() {
		JsonObject wrong = PilotServer.rejectedDetails("Bearer secret-token", "POST", "/mcp", "curl/8", "127.0.0.1");
		assertEquals("wrong token", wrong.get("reason").getAsString());
		assertEquals("POST /mcp", wrong.get("request").getAsString());
		assertEquals("127.0.0.1", wrong.get("from").getAsString());
		assertFalse(wrong.toString().contains("secret-token"));
		assertEquals("no Authorization header", PilotServer.rejectedDetails(null, "GET", "/mcp", null, null).get("reason").getAsString());
	}

	@Test
	public void rejectedDetailsOmitWhatIsMissingAndCutALongUserAgent() {
		JsonObject none = PilotServer.rejectedDetails(null, "GET", "/mcp", null, null);
		assertFalse(none.has("userAgent"));
		assertFalse(none.has("from"));
		assertEquals("no Authorization header: GET /mcp", PilotServer.rejectedMessage(none));

		String agent = PilotServer.rejectedDetails(null, "GET", "/mcp", "x".repeat(500), null).get("userAgent").getAsString();
		assertEquals(101, agent.length());
		assertTrue(agent.endsWith("…"));
		assertEquals("wrong token: POST /mcp, curl/8",
				PilotServer.rejectedMessage(PilotServer.rejectedDetails("Bearer a", "POST", "/mcp", "curl/8", null)));
	}

	@Test
	public void aThrownCallHasNoResultButAMessage() {
		List<byte[]> images = new ArrayList<>();
		assertTrue(PilotTools.resultText(null, images).startsWith("Failed"));
		assertTrue(images.isEmpty());
	}

	@Test
	public void resultTextJoinsTheTextAndDecodesTheImages() {
		JsonArray content = new JsonArray();
		content.add(item("text", "text", "one "));
		content.add(item("image", "data", Base64.getEncoder().encodeToString(new byte[] {1, 2, 3})));
		content.add(item("text", "text", "two"));
		JsonObject result = new JsonObject();
		result.add("content", content);
		List<byte[]> images = new ArrayList<>();
		assertEquals("one two", PilotTools.resultText(result, images));
		assertEquals(1, images.size());
		assertArrayEquals(new byte[] {1, 2, 3}, images.get(0));
	}

	private static JsonObject item(String type, String key, String value) {
		JsonObject item = new JsonObject();
		item.addProperty("type", type);
		item.addProperty(key, value);
		return item;
	}
}
