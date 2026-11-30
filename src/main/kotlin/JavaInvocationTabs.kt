package com.LazeroX

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonPrimitive
import com.intellij.execution.ExecutionListener
import com.intellij.execution.ExecutionManager
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.util.Disposer
import com.intellij.ui.EditorTextField
import com.intellij.ui.OnePixelSplitter
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBPanel
import com.intellij.ui.components.JBTabbedPane
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Dimension
import java.awt.Insets
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.net.SocketTimeoutException
import javax.swing.BoxLayout
import javax.swing.DefaultComboBoxModel
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.event.PopupMenuEvent
import javax.swing.event.PopupMenuListener

/** 按方法签名保留独立标签，切换方法时可继续编辑之前输入的参数。 */
internal class JavaInvocationTabs(private val project: Project, private val parent: Disposable) {
    // 使用普通页签布局，自定义标题直接位于标签行内，避免被滚动视口裁掉。
    private val tabs = JBTabbedPane()
    private val openTabs = mutableMapOf<String, JavaInvocationPanel>()
    private val cards = CardLayout()
    val component: JComponent = JBPanel<JBPanel<*>>(cards).apply {
        add(JBLabel("在 Java 方法上右键，选择在 Auto-JetTools 中调用。", SwingConstants.CENTER), "empty")
        add(tabs, "tabs")
    }

    /** 已有标签选中后恢复焦点，重载方法按各自签名单独打开。 */
    fun open(method: JavaMethodTarget) {
        val selected = openTabs.getOrPut(method.key) {
            val panel = JavaInvocationPanel(project, method)
            Disposer.register(parent, panel)
            tabs.addTab(method.name, null, panel, method.signature)
            tabs.setTabComponentAt(tabs.indexOfComponent(panel), tabHeader(method, panel))
            panel
        }
        cards.show(component, "tabs")
        tabs.selectedComponent = selected
    }

    /** 关闭按钮始终占据标题右侧的位置，并绑定具体面板，避免页签顺序变化后误关其他方法。 */
    private fun tabHeader(method: JavaMethodTarget, panel: JavaInvocationPanel) =
        JBPanel<JBPanel<*>>().apply {
            // 同一行按首选宽度排列，标题可用高度较小时关闭按钮也不会换到下一行。
            layout = BoxLayout(this, BoxLayout.LINE_AXIS)
            isOpaque = false
            add(JBLabel(method.name, AllIcons.Nodes.Method, SwingConstants.LEADING).apply {
                toolTipText = method.signature
                addMouseListener(object : MouseAdapter() {
                    override fun mousePressed(event: MouseEvent) {
                        if (SwingUtilities.isLeftMouseButton(event)) tabs.selectedComponent = panel
                    }
                })
            })
            add(JButton(AllIcons.Actions.Close).apply {
                rolloverIcon = AllIcons.Actions.CloseHovered
                isContentAreaFilled = false
                border = JBUI.Borders.empty(2, 4, 2, 2)
                // 使用主题图标和缩放后的边距，避免普通按钮的最小宽度撑开标签。
                preferredSize = Dimension(icon.iconWidth + insets.left + insets.right, icon.iconHeight + insets.top + insets.bottom)
                maximumSize = preferredSize
                toolTipText = "关闭 ${method.name}"
                accessibleContext.accessibleName = toolTipText
                addActionListener {
                    openTabs.remove(method.key)
                    tabs.remove(panel)
                    Disposer.dispose(panel)
                    if (openTabs.isEmpty()) cards.show(component, "empty")
                }
            })
        }
}

/** 通过应用本地入口执行方法，参数编辑器与运行会话生命周期相互独立。 */
private class JavaInvocationPanel(private val project: Project, private val method: JavaMethodTarget) :
    JBPanel<JavaInvocationPanel>(BorderLayout()), Disposable {
    private val sessions = ComboBox<LocalInvocationClient>()
    private val runButton = JButton("调用", AllIcons.Actions.Execute)
    private val status = JBLabel()
    private val parameterTabs = JBTabbedPane().apply {
        // 参数区沿用上方签名栏的左右边界，只保留主题给页签内容设置的上下间距。
        tabComponentInsets = tabComponentInsets?.let { Insets(it.top, 0, it.bottom, 0) }
    }
    private val argumentValues = method.parameters.map(::addParameterTab)
    private val result = textEditor("", true)
    private var invoking = false
    private var disposed = false

    init {
        sessions.addActionListener { updateControls() }
        // 首次启动的运行描述符可能晚于 processStarted 注册，展开列表时再对齐一次。
        sessions.addPopupMenuListener(object : PopupMenuListener {
            override fun popupMenuWillBecomeVisible(event: PopupMenuEvent) = refreshSessions()
            override fun popupMenuWillBecomeInvisible(event: PopupMenuEvent) = Unit
            override fun popupMenuCanceled(event: PopupMenuEvent) = Unit
        })
        runButton.addActionListener { invoke() }
        val controls = JBPanel<JBPanel<*>>(BorderLayout(JBUI.scale(8), 0)).apply {
            add(JBLabel("本地服务").apply { labelFor = sessions }, BorderLayout.WEST)
            add(sessions, BorderLayout.CENTER)
            add(runButton, BorderLayout.EAST)
        }
        val signature = JBTextField(method.signature, 12).apply {
            isEditable = false
            toolTipText = method.signature
            caretPosition = 0
            minimumSize = Dimension(0, preferredSize.height)
        }
        border = JBUI.Borders.empty(8)
        add(JBPanel<JBPanel<*>>(BorderLayout(0, JBUI.scale(6))).apply {
            add(controls, BorderLayout.NORTH)
            add(signature, BorderLayout.CENTER)
        }, BorderLayout.NORTH)
        add(OnePixelSplitter(true, 0.68f).apply {
            firstComponent = if (argumentValues.isEmpty()) JBLabel("此方法无需参数", SwingConstants.CENTER) else parameterTabs
            secondComponent = JBPanel<JBPanel<*>>(BorderLayout()).apply {
                add(JBLabel("返回值"), BorderLayout.NORTH)
                add(result, BorderLayout.CENTER)
            }
        }, BorderLayout.CENTER)
        add(status, BorderLayout.SOUTH)
        project.messageBus.connect(this).subscribe(ExecutionManager.EXECUTION_TOPIC, object : ExecutionListener {
            override fun processStarted(executorId: String, env: ExecutionEnvironment, handler: ProcessHandler) = onUi(::refreshSessions)
            override fun processTerminated(executorId: String, env: ExecutionEnvironment, handler: ProcessHandler, exitCode: Int) = onUi(::refreshSessions)
        })
        refreshSessions()
    }

    /** 每页保留独立输入控件，调用时读取当前选项或文本。 */
    private fun addParameterTab(parameter: JavaMethodTarget.Parameter): () -> JsonElement {
        val title = "${parameter.displayType} ${parameter.name}"
        val constants = parameter.enumConstants
        if (constants != null) {
            // null 是合法的枚举引用值，但不会与任何 Java 枚举常量名冲突。
            val choices = ComboBox((constants + "null").toTypedArray()).apply {
                isEditable = false
                accessibleContext.accessibleName = title
            }
            val page = JBPanel<JBPanel<*>>(BorderLayout()).apply { add(choices, BorderLayout.NORTH) }
            parameterTabs.addTab(parameter.name, null, page, title)
            return {
                val choice = choices.selectedItem as String
                if (choice == "null") JsonNull.INSTANCE else JsonPrimitive(choice)
            }
        }
        val field = textEditor(parameter.initialText)
        parameterTabs.addTab(parameter.name, null, field, title)
        return { parameter.value(field.text) }
    }

    /** 每个参数保留独立文档，切换页签时保留尚未提交的输入。 */
    private fun textEditor(initial: String, viewer: Boolean = false) = EditorTextField(
        initial, project, FileTypeManager.getInstance().getFileTypeByExtension("json")
    ).apply {
        setOneLineMode(false)
        isViewer = viewer
        addSettingsProvider { editor -> editor.settings.isLineNumbersShown = true }
        setDisposedWith(this@JavaInvocationPanel)
    }

    private fun refreshSessions() {
        val previous = sessions.selectedItem as? LocalInvocationClient
        val available = LocalInvocationClient.sessions(project)
        if ((0 until sessions.itemCount).map(sessions::getItemAt) != available) {
            sessions.model = DefaultComboBoxModel(available.toTypedArray())
            sessions.selectedItem = previous?.takeIf(available::contains) ?: available.singleOrNull()
        }
        updateControls()
    }

    private fun updateControls() {
        runButton.isEnabled = !invoking && sessions.selectedItem != null
        sessions.isEnabled = !invoking
        status.text = when {
            invoking -> "正在调用…"
            sessions.itemCount == 0 -> "请用 IDEA 的 Application 或 Spring Boot 配置启动本地服务。"
            sessions.selectedItem == null -> "请选择目标服务。"
            else -> ""
        }
    }

    /** 按源码顺序提交各参数的值，并在首次校验失败时切回对应参数。 */
    private fun invoke() {
        val session = sessions.selectedItem as? LocalInvocationClient ?: return
        if (invoking) return
        val arguments = JsonArray()
        method.parameters.forEachIndexed { index, parameter ->
            try {
                arguments.add(argumentValues[index]())
            } catch (error: RuntimeException) {
                parameterTabs.selectedIndex = index
                result.text = "参数 ${parameter.name}（${parameter.displayType}）：${error.message}"
                return
            }
        }
        invoking = true
        updateControls()
        result.text = ""
        ApplicationManager.getApplication().executeOnPooledThread {
            val message = try {
                val value = session.invoke(method.key, arguments)
                GsonBuilder().serializeNulls().setPrettyPrinting().disableHtmlEscaping().create().toJson(value)
            } catch (timeout: SocketTimeoutException) {
                "等待结果超时，服务可能仍在执行。"
            } catch (error: Exception) {
                error.message ?: error.javaClass.simpleName
            }
            onUi {
                invoking = false
                result.text = message
                refreshSessions()
            }
        }
    }

    /** 忽略关闭页签后到达的服务通知或调用结果。 */
    private fun onUi(action: () -> Unit) {
        ApplicationManager.getApplication().invokeLater { if (!disposed && !project.isDisposed) action() }
    }

    override fun dispose() { disposed = true }
}
