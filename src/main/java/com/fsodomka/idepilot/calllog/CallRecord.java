package com.fsodomka.idepilot.calllog;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.time.Instant;
import java.util.List;
import java.util.Locale;

/**
 * One tool call, or one event such as a client connecting or a request rejected, as the call log shows it. Immutable:
 * a finished call replaces its running record.
 *
 * @param start when the call began; for a repeated event, when it last happened
 * @param durationMs -1 while running; an event has none
 * @param tool the tool, or for an event its kind ("connected", "rejected")
 * @param arguments the call's arguments, or for an event its details
 * @param imagesEvicted the call returned images that were dropped to stay within the log's image budget
 * @param event not a tool call
 * @param count how many times the same event happened in a row; 1 for a call
 */
record CallRecord(long id, Instant start, long durationMs, String tool, JsonObject arguments, State state, String text,
		List<byte[]> images, boolean imagesEvicted, boolean event, int count) {
	enum State {RUNNING, OK, ERROR}

	/** The arguments that identify a call best, in the order they are looked for. */
	private static final List<String> SUMMARY_KEYS = List.of("id", "ref", "find", "window", "text", "script", "file", "key");
	private static final int SUMMARY_LENGTH = 60;

	static CallRecord running(long id, String tool, JsonObject arguments) {
		return new CallRecord(id, Instant.now(), -1, tool, arguments, State.RUNNING, "", List.of(), false, false, 1);
	}

	/** Something that is not a tool call; {@code error} marks one that was refused or failed. */
	static CallRecord event(long id, String kind, JsonObject details, boolean error, String message) {
		return new CallRecord(id, Instant.now(), 0, kind, details, error ? State.ERROR : State.OK, message, List.of(), false, true, 1);
	}

	CallRecord finished(boolean error, String resultText, List<byte[]> resultImages) {
		return new CallRecord(id, start, Math.max(0, Instant.now().toEpochMilli() - start.toEpochMilli()), tool, arguments,
				error ? State.ERROR : State.OK, resultText, resultImages, false, event, count);
	}

	CallRecord withoutImages() {
		return new CallRecord(id, start, durationMs, tool, arguments, state, text, List.of(), !images.isEmpty() || imagesEvicted, event, count);
	}

	/** This event once more, now. */
	CallRecord repeated() {
		return new CallRecord(id, Instant.now(), durationMs, tool, arguments, state, text, images, imagesEvicted, event, count + 1);
	}

	/** Whether this is the event of {@code kind} with these {@code details} and {@code message}. */
	boolean sameEvent(String kind, JsonObject details, String message) {
		return event && tool.equals(kind) && arguments.equals(details) && text.equals(message);
	}

	long imageBytes() {
		long bytes = 0;
		for (byte[] image : images) {
			bytes += image.length;
		}
		return bytes;
	}

	/** How long the call took ("12 ms"), or for a repeated event how often it happened ("×3"); "" for a running call or a single event. */
	String timing() {
		if (event) {
			return count > 1 ? "×" + count : "";
		}
		return durationMs >= 0 ? durationMs + " ms" : "";
	}

	/** The first of {@link #SUMMARY_KEYS} the call has, or for an event its message, shortened to one line, or "". */
	String summary() {
		if (event) {
			return shortened(text);
		}
		for (String key : SUMMARY_KEYS) {
			JsonElement value = arguments.get(key);
			if (value != null && value.isJsonPrimitive()) {
				return shortened(value.getAsString());
			}
		}
		return "";
	}

	private static String shortened(String text) {
		String line = text.strip().lines().findFirst().orElse("");
		return line.length() > SUMMARY_LENGTH ? line.substring(0, SUMMARY_LENGTH) + "…" : line;
	}

	/** Whether the tool, the arguments or the result contain {@code needle}, ignoring case. */
	boolean matches(String needle) {
		String lower = needle.toLowerCase(Locale.ROOT);
		return tool.toLowerCase(Locale.ROOT).contains(lower) || arguments.toString().toLowerCase(Locale.ROOT).contains(lower)
				|| text.toLowerCase(Locale.ROOT).contains(lower);
	}
}
