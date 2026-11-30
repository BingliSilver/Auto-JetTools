package com.LazeroX

import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.components.JBPanel
import com.intellij.util.IconUtil
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.CardLayout
import javax.swing.Icon
import javax.swing.JComponent

/** 为每个项目保留左侧导航和各工具页的编辑状态。 */
@Service(Service.Level.PROJECT)
internal class JetToolsWindow(private val project: Project) : Disposable {
    private val cards = CardLayout()
    private val pages = JBPanel<JBPanel<*>>(cards)
    private var activePage = Page.FORMATTER
    private val settings by lazy { AiSettingsPanel(project).also { pages.add(it, Page.SETTINGS.name) } }
    private val invocationTabs by lazy {
        JavaInvocationTabs(project, this).also { pages.add(it.component, Page.INVOCATION.name) }
    }

    private val navigation = ActionManager.getInstance().createActionToolbar(
        "AutoJetTools.Navigation",
        DefaultActionGroup(
            navigationAction(Page.FORMATTER, "格式化 JSON / Proto", AllIcons.Actions.ReformatCode),
            navigationAction(Page.INVOCATION, "调用 Java 方法", AllIcons.Debugger.EvaluateExpression),
            navigationAction(Page.SETTINGS, "设置", AllIcons.General.Settings)
        ),
        false
    ).apply {
        targetComponent = pages
        minimumButtonSize = JBUI.size(32, 32)
        component.border = JBUI.Borders.empty(4, 2)
    }

    val component: JComponent = JBPanel<JBPanel<*>>(BorderLayout()).apply {
        // 格式化页沿用原来的编辑器实例，切换功能时保留内容、折叠和撤销记录。
        pages.add(project.service<JsonToolWindowService>().getContent(), Page.FORMATTER.name)
        add(navigation.component, BorderLayout.WEST)
        add(pages, BorderLayout.CENTER)
    }

    /** 从格式化快捷键返回格式化页，即使上次打开的是 Java 方法调用。 */
    fun showFormatter() = selectPage(Page.FORMATTER)

    /** 打开指定方法的调用标签，同时选中左侧的 Java 方法入口。 */
    fun showInvocation(method: JavaMethodTarget) {
        invocationTabs.open(method)
        selectPage(Page.INVOCATION)
    }

    /** 调用页首次使用时才加载，避免为只用格式化的项目创建调试界面。 */
    private fun selectPage(page: Page) {
        if (page == Page.INVOCATION) {
            // 必须先挂载懒加载的调用页，CardLayout 才能选中它。
            invocationTabs.component
        }
        activePage = page
        if (page == Page.SETTINGS) settings
        cards.show(pages, page.name)
        navigation.updateActionsAsync()
    }

    /** 使用 IDEA 的纵向切换按钮，让图标选中样式跟随当前主题。 */
    private fun navigationAction(page: Page, title: String, icon: Icon) =
        object : ToggleAction(title, title, IconUtil.scale(icon, pages, 1.25f)) {
            /** 活动功能页保存在 Swing 界面线程。 */
            override fun getActionUpdateThread() = ActionUpdateThread.EDT

            /** 让图标高亮与当前展示的工具页一致。 */
            override fun isSelected(event: AnActionEvent) = activePage == page

            /** 已选页仍保持可见，只有选中另一页时才切换。 */
            override fun setSelected(event: AnActionEvent, state: Boolean) {
                if (state) selectPage(page)
            }
        }

    /** IDE 关闭项目时会自动释放注册到本服务下的页签与编辑组件。 */
    override fun dispose() = Unit

    private enum class Page { FORMATTER, INVOCATION, SETTINGS }

    companion object {
        /** 先让 IDEA 创建工具窗内容，再切换子页，避免首次打开时遗漏导航选择。 */
        fun show(project: Project, focus: Boolean = false, select: JetToolsWindow.() -> Unit) {
            val toolWindow = ToolWindowManager.getInstance(project).getToolWindow(JsonToolWindowService.TOOL_WINDOW_ID)
                ?: return
            val selectPage = Runnable { if (!project.isDisposed) project.service<JetToolsWindow>().select() }
            if (focus) toolWindow.activate(selectPage) else toolWindow.show(selectPage)
        }
    }
}
