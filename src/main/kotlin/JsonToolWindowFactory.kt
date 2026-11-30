package com.LazeroX

import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.ex.ToolWindowEx
import com.intellij.ui.content.ContentFactory

/**
 * 将左侧功能导航和项目级工具页挂载到 IDEA 工具窗。
 */
internal class JsonToolWindowFactory : ToolWindowFactory {
    /**
     * 工具窗对所有已打开项目始终可用。
     *
     * @param project 当前 IDEA 项目
     * @return 固定返回 true
     */
    override fun shouldBeAvailable(project: Project): Boolean = true

    /**
     * 初始化工具窗内容。
     *
     * @param project 当前 IDEA 项目，用于获取项目隔离的工具窗服务
     * @param toolWindow IDEA 已注册的工具窗实例
     */
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val content = ContentFactory.getInstance().createContent(
            project.service<JetToolsWindow>().component,
            null,
            false
        )
        toolWindow.contentManager.addContent(content)
        // 保留外侧 IDEA 工具窗入口，隐藏内容上方的平台标头，导航由左侧图标接管。
        (toolWindow as? ToolWindowEx)?.decorator?.isHeaderVisible = false
    }
}
