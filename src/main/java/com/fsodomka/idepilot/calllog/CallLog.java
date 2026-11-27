package com.fsodomka.idepilot.calllog;

import com.google.gson.JsonObject;
import com.intellij.ide.util.PropertiesComponent;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Logger;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

/**
 * The tool calls agents made, newest last, kept in memory only: at most {@code maxRecords}, and screenshots up to
 * {@code imageBudget} bytes in total, the oldest dropped first (a record then keeps its text). Records nothing while
 * {@code enabled} is false. Listeners are told after each change, on the thread that made it.
 */
public final class CallLog {
	private static final Logger LOG = Logger.getInstance(CallLog.class);
	private static final String RECORDING_KEY = "com.fsodomka.idepilot.recordCalls";
	static final long IMAGE_BUDGET = 256L << 20;
	public static final CallLog INSTANCE = new CallLog(200, IMAGE_BUDGET, CallLog::recording);

	private final int maxRecords;
	private final long imageBudget;
	private final BooleanSupplier enabled;
	private final List<CallRecord> records = new ArrayList<>();
	private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
	private long nextId = 1;

	CallLog(int maxRecords, long imageBudget, BooleanSupplier enabled) {
		this.maxRecords = maxRecords;
		this.imageBudget = imageBudget;
		this.enabled = enabled;
	}

	/**
	 * Whether the user turned on "Record and show tool calls": off by default, and off without an application, as in
	 * plain unit tests of the tools.
	 */
	public static boolean recording() {
		return ApplicationManager.getApplication() != null && PropertiesComponent.getInstance().getBoolean(RECORDING_KEY, false);
	}

	public static void setRecording(boolean recording) {
		PropertiesComponent.getInstance().setValue(RECORDING_KEY, recording, false);
	}

	/** Adds a running call and returns its id for {@link #end}, or 0 when not recording. */
	public long begin(String tool, JsonObject arguments) {
		if (!enabled.getAsBoolean()) {
			return 0;
		}
		long id;
		synchronized (this) {
			id = nextId++;
			add(CallRecord.running(id, tool, arguments.deepCopy()));
		}
		changed();
		return id;
	}

	/**
	 * Records something that is not a tool call, such as a client connecting or a request rejected. The same event
	 * again right after itself is counted in its record instead of added, so a flood of rejected requests cannot push
	 * the calls out of the log.
	 */
	public void event(String kind, boolean error, JsonObject details, String message) {
		if (!enabled.getAsBoolean()) {
			return;
		}
		synchronized (this) {
			int last = records.size() - 1;
			if (last >= 0 && records.get(last).sameEvent(kind, details, message)) {
				records.set(last, records.get(last).repeated());
			} else {
				add(CallRecord.event(nextId++, kind, details.deepCopy(), error, message));
			}
		}
		changed();
	}

	/** Completes the call {@code id}; ignored for 0 and for a call already dropped. */
	public void end(long id, boolean error, String text, List<byte[]> images) {
		if (id == 0) {
			return;
		}
		synchronized (this) {
			int index = indexOf(id);
			if (index < 0) {
				return;
			}
			records.set(index, records.get(index).finished(error, text, images));
			long bytes = 0;
			for (CallRecord record : records) {
				bytes += record.imageBytes();
			}
			for (int i = 0; i < records.size() && bytes > imageBudget; i++) {
				CallRecord record = records.get(i);
				if (record.imageBytes() > 0) {
					bytes -= record.imageBytes();
					records.set(i, record.withoutImages());
				}
			}
		}
		changed();
	}

	synchronized void clear() {
		records.clear();
		changed();
	}

	/** The records, newest first. */
	synchronized List<CallRecord> snapshot() {
		List<CallRecord> copy = new ArrayList<>(records);
		Collections.reverse(copy);
		return copy;
	}

	void addListener(Runnable listener) {
		listeners.add(listener);
	}

	void removeListener(Runnable listener) {
		listeners.remove(listener);
	}

	/** Appends {@code record}, dropping the oldest past {@code maxRecords}. Call while holding the lock. */
	private void add(CallRecord record) {
		records.add(record);
		if (records.size() > maxRecords) {
			records.remove(0);
		}
	}

	private int indexOf(long id) {
		for (int i = records.size() - 1; i >= 0; i--) {
			if (records.get(i).id() == id) {
				return i;
			}
		}
		return -1;
	}

	private void changed() {
		for (Runnable listener : listeners) {
			try {
				listener.run();
			} catch (RuntimeException e) {
				LOG.warn("Call log listener failed", e);
			}
		}
	}
}
