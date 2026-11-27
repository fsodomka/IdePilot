package com.fsodomka.idepilot.calllog;

import com.google.gson.JsonObject;
import org.junit.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** The call log's bounds, the lifecycle of a record, and the one-line summary of a call. */
public class CallLogTest {
	private static JsonObject args(String key, String value) {
		JsonObject arguments = new JsonObject();
		arguments.addProperty(key, value);
		return arguments;
	}

	private static byte[] bytes(int size) {
		return new byte[size];
	}

	@Test
	public void aCallIsRunningUntilItEnds() {
		CallLog log = new CallLog(10, 1000, () -> true);
		long id = log.begin("pilot_click", args("ref", "e1"));
		CallRecord running = log.snapshot().get(0);
		assertEquals(CallRecord.State.RUNNING, running.state());
		assertEquals(-1, running.durationMs());

		log.end(id, false, "Clicked e1", List.of());
		CallRecord done = log.snapshot().get(0);
		assertEquals(CallRecord.State.OK, done.state());
		assertEquals("Clicked e1", done.text());
		assertTrue(done.durationMs() >= 0);
		log.end(log.begin("pilot_type", new JsonObject()), true, "boom", List.of());
		assertEquals(CallRecord.State.ERROR, log.snapshot().get(0).state());
	}

	@Test
	public void snapshotIsNewestFirst() {
		CallLog log = new CallLog(10, 1000, () -> true);
		log.begin("first", new JsonObject());
		log.begin("second", new JsonObject());
		assertEquals("second", log.snapshot().get(0).tool());
		assertEquals("first", log.snapshot().get(1).tool());
	}

	@Test
	public void recordsNothingWhileDisabled() {
		AtomicBoolean enabled = new AtomicBoolean(false);
		CallLog log = new CallLog(10, 1000, enabled::get);
		long id = log.begin("pilot_click", new JsonObject());
		assertEquals(0, id);
		log.end(id, false, "ignored", List.of());
		assertTrue(log.snapshot().isEmpty());

		enabled.set(true);
		log.begin("pilot_click", new JsonObject());
		assertEquals(1, log.snapshot().size());
	}

	@Test
	public void oldestRecordsAreDroppedPastTheCount() {
		CallLog log = new CallLog(3, 1000, () -> true);
		long first = log.begin("t1", new JsonObject());
		for (int i = 2; i <= 4; i++) {
			log.begin("t" + i, new JsonObject());
		}
		assertEquals(List.of("t4", "t3", "t2"), log.snapshot().stream().map(CallRecord::tool).toList());
		log.end(first, false, "late", List.of()); // its record is gone
		assertEquals(3, log.snapshot().size());
	}

	@Test
	public void oldestImagesAreDroppedPastTheBudgetButTheirTextStays() {
		CallLog log = new CallLog(10, 250, () -> true);
		for (int i = 1; i <= 3; i++) {
			log.end(log.begin("shot" + i, new JsonObject()), false, "text" + i, List.of(bytes(100)));
		}
		List<CallRecord> records = log.snapshot();
		assertEquals("shot1", records.get(2).tool()); // the oldest
		assertEquals(List.of(), records.get(2).images());
		assertTrue(records.get(2).imagesEvicted());
		assertEquals("text1", records.get(2).text());
		assertEquals(1, records.get(1).images().size());
		assertFalse(records.get(1).imagesEvicted());
		assertEquals(1, records.get(0).images().size());
	}

	@Test
	public void anImageLargerThanTheBudgetIsDroppedToo() {
		CallLog log = new CallLog(10, 50, () -> true);
		log.end(log.begin("shot", new JsonObject()), false, "text", List.of(bytes(100)));
		CallRecord record = log.snapshot().get(0);
		assertTrue(record.images().isEmpty());
		assertTrue(record.imagesEvicted());
	}

	@Test
	public void clearEmptiesTheLogAndListenersAreTold() {
		CallLog log = new CallLog(10, 1000, () -> true);
		AtomicInteger changes = new AtomicInteger();
		Runnable listener = changes::incrementAndGet;
		log.addListener(listener);
		long id = log.begin("a", new JsonObject());
		log.end(id, false, "x", List.of());
		log.clear();
		assertEquals(3, changes.get());
		assertTrue(log.snapshot().isEmpty());

		log.removeListener(listener);
		log.begin("b", new JsonObject());
		assertEquals(3, changes.get());
	}

	@Test
	public void aFailingListenerDoesNotBreakRecording() {
		CallLog log = new CallLog(10, 1000, () -> true);
		log.addListener(() -> {
			throw new IllegalStateException("listener");
		});
		log.begin("a", new JsonObject());
		assertEquals(1, log.snapshot().size());
	}

	@Test
	public void eventsAreRecordedOnlyWhileRecording() {
		AtomicBoolean enabled = new AtomicBoolean(false);
		CallLog log = new CallLog(10, 1000, enabled::get);
		log.event("rejected", true, args("reason", "wrong token"), "wrong token: POST /mcp");
		assertTrue(log.snapshot().isEmpty());

		enabled.set(true);
		log.event("rejected", true, args("reason", "wrong token"), "wrong token: POST /mcp");
		CallRecord record = log.snapshot().get(0);
		assertTrue(record.event());
		assertEquals(CallRecord.State.ERROR, record.state());
		assertEquals("rejected", record.tool());
		assertEquals("wrong token: POST /mcp", record.summary());
		assertEquals(1, record.count());
	}

	@Test
	public void theSameEventInARowIsCountedNotAdded() {
		CallLog log = new CallLog(10, 1000, () -> true);
		for (int i = 0; i < 5; i++) {
			log.event("rejected", true, args("reason", "wrong token"), "wrong token: POST /mcp");
		}
		assertEquals(1, log.snapshot().size());
		assertEquals(5, log.snapshot().get(0).count());
	}

	@Test
	public void aDifferentEventOrACallBetweenStartsANewRecord() {
		CallLog log = new CallLog(10, 1000, () -> true);
		log.event("rejected", true, args("reason", "wrong token"), "wrong token: POST /mcp");
		log.event("rejected", true, args("reason", "no Authorization header"), "no Authorization header: POST /mcp");
		log.begin("pilot_click", new JsonObject());
		log.event("rejected", true, args("reason", "no Authorization header"), "no Authorization header: POST /mcp");
		assertEquals(4, log.snapshot().size());
		assertEquals(List.of(1, 1, 1), log.snapshot().stream().filter(CallRecord::event).map(CallRecord::count).toList());
	}

	@Test
	public void aFloodOfEventsStaysWithinTheCount() {
		CallLog log = new CallLog(3, 1000, () -> true);
		for (int i = 0; i < 20; i++) {
			log.event("rejected", true, args("from", "10.0.0." + i), "rejected " + i);
		}
		assertEquals(3, log.snapshot().size());
		assertEquals("rejected 19", log.snapshot().get(0).summary());
	}

	private static CallRecord call(JsonObject arguments) {
		return CallRecord.running(1, "pilot_x", arguments);
	}

	@Test
	public void summaryIsTheFirstIdentifyingArgumentOnOneLine() {
		assertEquals("e12", call(args("ref", "e12")).summary());
		JsonObject both = args("text", "typed");
		both.addProperty("ref", "e3");
		assertEquals("e3", call(both).summary()); // ref comes before text
		assertEquals("def x = 1", call(args("script", "  def x = 1\nreturn x")).summary());
		assertEquals("", call(new JsonObject()).summary());
		assertEquals("a".repeat(60) + "…", call(args("text", "a".repeat(80))).summary());
	}

	@Test
	public void searchMatchesToolArgumentsAndResultIgnoringCase() {
		CallRecord record = call(args("find", "Needle")).finished(false, "Result TEXT", List.of());
		assertTrue(record.matches("pilot_X"));
		assertTrue(record.matches("needle"));
		assertTrue(record.matches("result text"));
		assertFalse(record.matches("absent"));
	}
}
