package com.fsodomka.idepilot.calllog;

import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowFactory;
import com.intellij.openapi.wm.ToolWindowManager;
import com.intellij.ui.content.Content;
import com.intellij.ui.content.ContentFactory;
import org.jetbrains.annotations.NotNull;

/** The "IDE Pilot Calls" tool window, which shows the call log; available only while the setting records calls. */
public final class CallsToolWindowFactory implements ToolWindowFactory, DumbAware {
	static final String ID = "IDE Pilot Calls";

	@Override
	public boolean shouldBeAvailable(@NotNull Project project) {
		return CallLog.recording();
	}

	@Override
	public void createToolWindowContent(@NotNull Project project, @NotNull ToolWindow toolWindow) {
		Content content = ContentFactory.getInstance().createContent(new CallsPanel(CallLog.INSTANCE, toolWindow.getDisposable()), "", false);
		toolWindow.getContentManager().addContent(content);
	}

	/** Shows or hides the tool window's stripe button in every open project. Call on the EDT. */
	public static void setAvailable(boolean available) {
		for (Project project : ProjectManager.getInstance().getOpenProjects()) {
			ToolWindow toolWindow = ToolWindowManager.getInstance(project).getToolWindow(ID);
			if (toolWindow != null) {
				toolWindow.setAvailable(available);
			}
		}
	}
}
