package com.fsodomka.idepilot.calllog;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.intellij.icons.AllIcons;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionToolbar;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.editor.colors.EditorColorsManager;
import com.intellij.openapi.editor.colors.EditorFontType;
import com.intellij.openapi.ide.CopyPasteManager;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.DumbAwareToggleAction;
import com.intellij.openapi.fileChooser.FileChooserFactory;
import com.intellij.openapi.fileChooser.FileSaverDescriptor;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vfs.VirtualFileWrapper;
import com.intellij.openapi.util.Disposer;
import com.intellij.ui.ColoredListCellRenderer;
import com.intellij.ui.DocumentAdapter;
import com.intellij.ui.JBColor;
import com.intellij.ui.JBSplitter;
import com.intellij.ui.SearchTextField;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBList;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextArea;
import com.intellij.ui.components.panels.VerticalLayout;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.NotNull;

import javax.imageio.ImageIO;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.ListCellRenderer;
import javax.swing.Scrollable;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.Transferable;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The call log window: the calls newest first on the left, the selected call's arguments, result and images on the
 * right. With Follow on, the newest call stays selected; selecting an older one, or scrolling the list away from the
 * newest, turns it off.
 */
final class CallsPanel extends JPanel implements Disposable {
	private static final String ALL = "All";
	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());
	private static final Gson PRETTY = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

	private final CallLog log;
	private final DefaultListModel<CallRecord> model = new DefaultListModel<>();
	private final JBList<CallRecord> list = new JBList<>(model);
	private final ComboBox<String> toolFilter = new ComboBox<>();
	private final SearchTextField search = new SearchTextField();
	private final Detail detail = new Detail();
	private final ActionToolbar toolbar;
	private final AtomicBoolean refreshQueued = new AtomicBoolean();
	private final Runnable listener = this::queueRefresh;
	private boolean follow = true;
	private boolean errorsOnly;
	/** True while the panel itself changes the list, its filters or its scroll position. */
	private boolean updating;
	/** The record the detail pane shows, to rebuild it only when that record changed. */
	private CallRecord shown;

	CallsPanel(CallLog log, Disposable parent) {
		super(new BorderLayout());
		this.log = log;
		list.setCellRenderer(new RowRenderer());
		list.setEmptyText("No calls recorded yet");
		list.addListSelectionListener(e -> {
			if (!updating && !e.getValueIsAdjusting()) {
				if (list.getSelectedIndex() > 0) {
					followOff();
				}
				showDetail(list.getSelectedValue());
			}
		});
		JBScrollPane listScroll = new JBScrollPane(list);
		listScroll.getVerticalScrollBar().addAdjustmentListener(e -> {
			if (!updating && listScroll.getVerticalScrollBar().getValue() > 0) {
				followOff();
			}
		});

		toolFilter.addItem(ALL);
		toolFilter.addActionListener(e -> {
			if (!updating) {
				refresh();
			}
		});
		search.addDocumentListener(new DocumentAdapter() {
			@Override
			protected void textChanged(@NotNull DocumentEvent e) {
				refresh();
			}
		});

		DefaultActionGroup group = new DefaultActionGroup();
		group.add(new DumbAwareAction("Clear", "Remove all recorded calls", AllIcons.Actions.GC) {
			@Override
			public void actionPerformed(@NotNull AnActionEvent e) {
				log.clear();
			}
		});
		group.add(new DumbAwareAction("Copy", "Copy the selected call's tool, arguments and result", AllIcons.Actions.Copy) {
			@Override
			public void update(@NotNull AnActionEvent e) {
				e.getPresentation().setEnabled(list.getSelectedValue() != null);
			}

			@Override
			public @NotNull ActionUpdateThread getActionUpdateThread() {
				return ActionUpdateThread.EDT;
			}

			@Override
			public void actionPerformed(@NotNull AnActionEvent e) {
				CallRecord record = list.getSelectedValue();
				if (record != null) {
					CopyPasteManager.getInstance().setContents(new StringSelection(asText(record)));
				}
			}
		});
		group.add(new DumbAwareToggleAction("Follow", "Keep the newest call selected", AllIcons.RunConfigurations.Scroll_down) {
			@Override
			public boolean isSelected(@NotNull AnActionEvent e) {
				return follow;
			}

			@Override
			public void setSelected(@NotNull AnActionEvent e, boolean state) {
				follow = state;
				refresh();
			}

			@Override
			public @NotNull ActionUpdateThread getActionUpdateThread() {
				return ActionUpdateThread.EDT;
			}
		});
		group.add(new DumbAwareToggleAction("Errors Only", "Show only calls that failed", AllIcons.General.Filter) {
			@Override
			public boolean isSelected(@NotNull AnActionEvent e) {
				return errorsOnly;
			}

			@Override
			public void setSelected(@NotNull AnActionEvent e, boolean state) {
				errorsOnly = state;
				refresh();
			}

			@Override
			public @NotNull ActionUpdateThread getActionUpdateThread() {
				return ActionUpdateThread.EDT;
			}
		});
		toolbar = ActionManager.getInstance().createActionToolbar("IdePilotCalls", group, true);
		toolbar.setTargetComponent(this);

		JPanel filters = new JPanel(new FlowLayout(FlowLayout.LEFT, JBUI.scale(6), 0));
		filters.add(new JBLabel("Tool:"));
		filters.add(toolFilter);
		filters.add(search);
		JPanel top = new JPanel(new BorderLayout());
		top.add(toolbar.getComponent(), BorderLayout.WEST);
		top.add(filters, BorderLayout.CENTER);

		JBSplitter split = new JBSplitter(false, 0.4f);
		split.setFirstComponent(listScroll);
		split.setSecondComponent(detail);
		add(top, BorderLayout.NORTH);
		add(split, BorderLayout.CENTER);

		log.addListener(listener);
		Disposer.register(parent, this);
		refresh();
	}

	@Override
	public void dispose() {
		log.removeListener(listener);
	}

	private void followOff() {
		if (follow) {
			follow = false;
			toolbar.updateActionsAsync();
		}
	}

	/** Called on any thread; refreshes once on the EDT however many changes arrive meanwhile. */
	private void queueRefresh() {
		if (refreshQueued.compareAndSet(false, true)) {
			ApplicationManager.getApplication().invokeLater(() -> {
				refreshQueued.set(false);
				refresh();
			}, ModalityState.any());
		}
	}

	private void refresh() {
		List<CallRecord> all = log.snapshot();
		CallRecord selected = list.getSelectedValue();
		updating = true;
		try {
			updateToolChoices(all);
			String tool = (String) toolFilter.getSelectedItem();
			String needle = search.getText().strip();
			List<CallRecord> rows = new ArrayList<>();
			for (CallRecord record : all) {
				if ((ALL.equals(tool) || record.tool().equals(tool)) && (!errorsOnly || record.state() == CallRecord.State.ERROR)
						&& (needle.isEmpty() || record.matches(needle))) {
					rows.add(record);
				}
			}
			model.clear();
			model.addAll(rows);
			int index = follow && !rows.isEmpty() ? 0 : indexOf(rows, selected);
			if (index >= 0) {
				list.setSelectedIndex(index);
				list.ensureIndexIsVisible(index);
			} else {
				list.clearSelection();
			}
		} finally {
			updating = false;
		}
		toolbar.updateActionsAsync();
		showDetail(list.getSelectedValue());
	}

	/** Lists the tools in the log in the Tool combo, keeping the choice while that tool is still there. */
	private void updateToolChoices(List<CallRecord> all) {
		TreeSet<String> tools = new TreeSet<>();
		for (CallRecord record : all) {
			tools.add(record.tool());
		}
		String selected = (String) toolFilter.getSelectedItem();
		List<String> items = new ArrayList<>();
		items.add(ALL);
		items.addAll(tools);
		boolean same = toolFilter.getItemCount() == items.size();
		for (int i = 0; same && i < items.size(); i++) {
			same = items.get(i).equals(toolFilter.getItemAt(i));
		}
		if (!same) {
			toolFilter.removeAllItems();
			items.forEach(toolFilter::addItem);
			toolFilter.setSelectedItem(items.contains(selected) ? selected : ALL);
		}
	}

	private static int indexOf(List<CallRecord> rows, CallRecord record) {
		for (int i = 0; record != null && i < rows.size(); i++) {
			if (rows.get(i).id() == record.id()) {
				return i;
			}
		}
		return -1;
	}

	private void showDetail(CallRecord record) {
		if (record != shown) {
			shown = record;
			detail.show(record);
		}
	}

	private static String asText(CallRecord record) {
		String timing = record.timing();
		return record.tool() + " " + record.state() + (timing.isEmpty() ? "" : " " + timing)
				+ "\n\nArguments:\n" + PRETTY.toJson(record.arguments()) + "\n\nResult:\n" + record.text();
	}

	/** A row: time, tool and summary on the left, the duration in a right-aligned column. */
	private static final class RowRenderer implements ListCellRenderer<CallRecord> {
		private final Left left = new Left();
		private final JBLabel duration = new JBLabel();
		private final JPanel row = new JPanel(new BorderLayout());

		RowRenderer() {
			duration.setFont(JBUI.Fonts.smallFont());
			duration.setBorder(JBUI.Borders.empty(0, 8));
			row.add(left, BorderLayout.CENTER);
			row.add(duration, BorderLayout.EAST);
		}

		@Override
		public Component getListCellRendererComponent(JList<? extends CallRecord> list, CallRecord record, int index,
				boolean selected, boolean hasFocus) {
			left.getListCellRendererComponent(list, record, index, selected, hasFocus);
			// not left.getBackground(): an unselected left has none and would inherit the row's previous, selected one
			row.setBackground(selected ? list.getSelectionBackground() : list.getBackground());
			duration.setText(record.state() == CallRecord.State.RUNNING ? "running…" : record.timing());
			duration.setForeground(selected ? list.getSelectionForeground() : UIUtil.getContextHelpForeground());
			return row;
		}

		private static final class Left extends ColoredListCellRenderer<CallRecord> {
			@Override
			protected void customizeCellRenderer(@NotNull JList<? extends CallRecord> list, CallRecord record, int index,
					boolean selected, boolean hasFocus) {
				append(TIME.format(record.start()) + "  ", SimpleTextAttributes.GRAYED_ATTRIBUTES);
				append(record.tool(), switch (record.state()) {
					case ERROR -> new SimpleTextAttributes(SimpleTextAttributes.STYLE_BOLD, JBColor.RED);
					case RUNNING -> SimpleTextAttributes.GRAYED_BOLD_ATTRIBUTES;
					case OK -> SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES;
				});
				if (!record.summary().isEmpty()) {
					append("  " + record.summary(), SimpleTextAttributes.GRAYED_ATTRIBUTES);
				}
			}
		}
	}

	/** The selected call: a header, its arguments, a script if it has one, its result, and its images. */
	private static final class Detail extends JPanel {
		private final Column column = new Column();
		private final JBScrollPane scroll = new JBScrollPane(column);
		private long shownId;

		Detail() {
			super(new BorderLayout());
			add(scroll, BorderLayout.CENTER);
		}

		/** Shows {@code record}; a different call starts at the top, the same call finishing keeps the scroll position. */
		void show(CallRecord record) {
			boolean otherCall = record == null || record.id() != shownId;
			shownId = record == null ? 0 : record.id();
			column.removeAll();
			if (record != null) {
				column.add(header(record));
				JsonObject arguments = record.arguments().deepCopy();
				String script = arguments.has("script") && arguments.get("script").isJsonPrimitive()
						? arguments.remove("script").getAsString() : null;
				column.add(section(record.event() ? "Details" : "Arguments"));
				column.add(text(arguments.size() == 0 ? "(none)" : PRETTY.toJson(arguments)));
				if (script != null) {
					JButton copy = new JButton("Copy script");
					copy.addActionListener(e -> CopyPasteManager.getInstance().setContents(new StringSelection(script)));
					JPanel title = new JPanel(new FlowLayout(FlowLayout.LEFT, JBUI.scale(8), 0));
					title.add(section("Script"));
					title.add(copy);
					column.add(title);
					column.add(text(script));
				}
				column.add(section(record.event() ? "Message" : "Result"));
				column.add(text(record.state() == CallRecord.State.RUNNING ? "(running)" : record.text().isEmpty() ? "(empty)" : record.text()));
				List<byte[]> images = record.images();
				for (int i = 0; i < images.size(); i++) {
					column.add(image(images.get(i), imageName(record, i)));
				}
				if (record.imagesEvicted()) {
					column.add(new JBLabel("Screenshots dropped: the log keeps at most " + (CallLog.IMAGE_BUDGET >> 20) + " MB of images."));
				}
			}
			column.revalidate();
			column.repaint();
			if (otherCall) {
				SwingUtilities.invokeLater(() -> scroll.getViewport().setViewPosition(new Point()));
			}
		}

		private static JComponent header(CallRecord record) {
			String timing = record.timing();
			JBLabel header = new JBLabel(record.tool() + "  " + record.state() + (timing.isEmpty() ? "" : "  " + timing) + "  "
					+ TIME.format(record.start()));
			header.setFont(header.getFont().deriveFont(Font.BOLD));
			if (record.state() == CallRecord.State.ERROR) {
				header.setForeground(JBColor.RED);
			}
			return header;
		}

		private static JBLabel section(String title) {
			JBLabel label = new JBLabel(title);
			label.setForeground(UIUtil.getContextHelpForeground());
			label.setComponentStyle(UIUtil.ComponentStyle.SMALL);
			return label;
		}

		private static JBTextArea text(String text) {
			JBTextArea area = new JBTextArea(text);
			area.setEditable(false);
			area.setLineWrap(true);
			area.setFont(EditorColorsManager.getInstance().getGlobalScheme().getFont(EditorFontType.PLAIN));
			area.setBorder(JBUI.Borders.empty(2));
			return area;
		}

		/** The file name offered for image {@code index} of {@code record}: its {@code window} argument, else "screenshot". */
		private static String imageName(CallRecord record, int index) {
			JsonElement window = record.arguments().get("window");
			String name = window != null && window.isJsonPrimitive() ? window.getAsString().replaceAll("[\\\\/:*?\"<>|]", "_").strip() : "";
			return (name.isEmpty() ? "screenshot" : name) + (index == 0 ? "" : "-" + (index + 1)) + ".png";
		}

		private static JComponent image(byte[] png, String fileName) {
			try {
				BufferedImage image = ImageIO.read(new ByteArrayInputStream(png));
				if (image == null) {
					return new JBLabel("(unreadable image)");
				}
				JButton copy = new JButton("Copy image");
				copy.addActionListener(e -> CopyPasteManager.getInstance().setContents(new ImageSelection(image)));
				JBLabel size = new JBLabel(Math.max(1, png.length / 1024) + " KB");
				size.setForeground(UIUtil.getContextHelpForeground());
				JPanel copyRow = new JPanel(new FlowLayout(FlowLayout.LEFT, JBUI.scale(8), 0));
				JButton save = new JButton("Save image");
				save.addActionListener(e -> {
					VirtualFileWrapper target = FileChooserFactory.getInstance()
							.createSaveFileDialog(new FileSaverDescriptor("Save Image", "Save the image as a PNG file", "png"), save)
							.save((Path) null, fileName);
					if (target != null) {
						try {
							Files.write(target.getFile().toPath(), png);
						} catch (IOException ex) {
							Messages.showErrorDialog(save, ex.getMessage(), "Could Not Save the Image");
						}
					}
				});
				copyRow.add(copy);
				copyRow.add(save);
				copyRow.add(size);
				JPanel panel = new JPanel(new VerticalLayout(JBUI.scale(4)));
				panel.add(copyRow);
				panel.add(new ScaledImage(image));
				return panel;
			} catch (IOException e) {
				return new JBLabel("(unreadable image)");
			}
		}
	}

	/** An image on the clipboard. */
	private record ImageSelection(BufferedImage image) implements Transferable {
		@Override
		public DataFlavor[] getTransferDataFlavors() {
			return new DataFlavor[]{DataFlavor.imageFlavor};
		}

		@Override
		public boolean isDataFlavorSupported(DataFlavor flavor) {
			return DataFlavor.imageFlavor.equals(flavor);
		}

		@Override
		public @NotNull Object getTransferData(DataFlavor flavor) throws UnsupportedFlavorException {
			if (!isDataFlavorSupported(flavor)) {
				throw new UnsupportedFlavorException(flavor);
			}
			return image;
		}
	}

	/** A vertical stack as wide as the scroll pane's viewport. */
	private static final class Column extends JPanel implements Scrollable {
		Column() {
			super(new VerticalLayout(JBUI.scale(4)));
			setBorder(JBUI.Borders.empty(6));
		}

		@Override
		public Dimension getPreferredScrollableViewportSize() {
			return getPreferredSize();
		}

		@Override
		public int getScrollableUnitIncrement(Rectangle visibleRect, int orientation, int direction) {
			return JBUI.scale(16);
		}

		@Override
		public int getScrollableBlockIncrement(Rectangle visibleRect, int orientation, int direction) {
			return orientation == SwingConstants.VERTICAL ? visibleRect.height : visibleRect.width;
		}

		@Override
		public boolean getScrollableTracksViewportWidth() {
			return true;
		}

		@Override
		public boolean getScrollableTracksViewportHeight() {
			return false;
		}
	}

	/** An image drawn as wide as its parent allows, never larger than it is. */
	private static final class ScaledImage extends JComponent {
		private final BufferedImage image;

		ScaledImage(BufferedImage image) {
			this.image = image;
		}

		private int width() {
			int available = getParent() != null ? getParent().getWidth() - JBUI.scale(12) : image.getWidth();
			return Math.max(1, Math.min(image.getWidth(), available > 0 ? available : image.getWidth()));
		}

		@Override
		public Dimension getPreferredSize() {
			int width = width();
			return new Dimension(width, Math.max(1, width * image.getHeight() / image.getWidth()));
		}

		@Override
		protected void paintComponent(Graphics g) {
			Graphics2D g2 = (Graphics2D) g.create();
			try {
				g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
				Dimension size = getPreferredSize();
				g2.drawImage(image, 0, 0, size.width, size.height, null);
				g2.setColor(new Color(0, 0, 0, 40));
				g2.drawRect(0, 0, size.width - 1, size.height - 1);
			} finally {
				g2.dispose();
			}
		}
	}
}
