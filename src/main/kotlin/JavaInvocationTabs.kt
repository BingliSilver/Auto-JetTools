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
import com.intellij.ide.util.PropertiesComponent
import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorColorsListener
import com.intellij.openapi.editor.colors.EditorColorsScheme
import com.intellij.openapi.editor.ex.EditorEventMulticasterEx
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.DumbAwareAction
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
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import javax.swing.BoxLayout
import javax.swing.DefaultComboBoxModel
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JScrollPane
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

    // 系统可能在按下或释放鼠标时触发菜单，两处都检查平台的弹出手势。
    private val popupListener = object : MouseAdapter() {
        override fun mousePressed(event: MouseEvent) = showTabMenu(event)
        override fun mouseReleased(event: MouseEvent) = showTabMenu(event)
    }

    init {
        // 标签标题周围的留白由页签容器接收鼠标事件。
        tabs.addMouseListener(popupListener)
    }

    /** 按右键命中的页签和当时的排列顺序确定各菜单项的关闭范围。 */
    private fun showTabMenu(event: MouseEvent) {
        if (!event.isPopupTrigger) return
        val point = SwingUtilities.convertPoint(event.component, event.point, tabs)
        val index = tabs.indexAtLocation(point.x, point.y)
        if (index < 0) return

        // 先保存面板引用，批量移除时后续页签的下标会发生变化。
        val panels = (0 until tabs.tabCount).map { tabs.getComponentAt(it) as JavaInvocationPanel }
        val actions = DefaultActionGroup()
        fun addCloseItem(title: String, targets: List<JavaInvocationPanel>) {
            actions.add(object : DumbAwareAction(title) {
                override fun getActionUpdateThread() = ActionUpdateThread.BGT

                // 可用状态只依赖打开菜单时的目标快照，无需读取 Swing 控件。
                override fun update(e: AnActionEvent) { e.presentation.isEnabled = targets.isNotEmpty() }

                override fun actionPerformed(e: AnActionEvent) { targets.forEach(::closeTab) }
            })
        }
        addCloseItem("关闭", listOf(panels[index]))
        addCloseItem("关闭其他标签", panels.filterIndexed { position, _ -> position != index })
        addCloseItem("关闭所有标签", panels)
        addCloseItem("关闭左侧标签", panels.take(index))
        addCloseItem("关闭右侧标签", panels.drop(index + 1))
        // 使用 IDE 的动作菜单，使间距、选中背景和禁用状态跟随当前主题。
        ActionManager.getInstance().createActionPopupMenu("AutoJetTools.InvocationTabPopup", actions)
            .component.show(tabs, point.x, point.y)
    }

    /** 统一移除标签并释放其编辑器和定时器，最后一个标签关闭后恢复空状态。 */
    private fun closeTab(panel: JavaInvocationPanel) {
        if (!openTabs.remove(panel.method.key, panel)) return
        tabs.remove(panel)
        Disposer.dispose(panel)
        if (openTabs.isEmpty()) cards.show(component, "empty")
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
            addMouseListener(popupListener)
            add(JBLabel(method.name, AllIcons.Nodes.Method, SwingConstants.LEADING).apply {
                toolTipText = method.signature
                addMouseListener(popupListener)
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
                addMouseListener(popupListener)
                addActionListener { closeTab(panel) }
            })
        }
}

/** 通过本地组件或 IDEA 调试会话执行方法，参数编辑器与运行会话生命周期相互独立。 */
private class JavaInvocationPanel(private val project: Project, val method: JavaMethodTarget) :
    JBPanel<JavaInvocationPanel>(BorderLayout()), Disposable {
    private val sessions = ComboBox<LocalInvocationClient>()
    private val preferenceKey = "autoJetTools.invocation.service.${method.moduleName ?: method.owner}"
    private var refreshing = false
    private var manualSelection: LocalInvocationClient? = null
    // 运行描述符和 Spring 就绪信息可能在进程启动通知之后才出现。
    private val sessionTimer = javax.swing.Timer(1500) { if (isShowing && !invoking && !sessions.isPopupVisible) refreshSessions() }
    private val runButton = JButton("调用", AllIcons.Actions.Execute)
    private val generateButton = JButton("AI 生成参数")
    private var generating = false
    private val status = JBLabel()
    private val parameterTabs = JBTabbedPane().apply {
        // 参数区沿用上方签名栏的左右边界，只保留主题给页签内容设置的上下间距。
        tabComponentInsets = tabComponentInsets?.let { Insets(it.top, 0, it.bottom, 0) }
    }
    private val jsonFields = mutableListOf<EditorTextField>()
    private val argumentValues = method.parameters.map(::addParameterTab)
    private val result = textEditor("", true)
    private var invoking = false
    private var disposed = false

    init {
        val fontEvents = project.messageBus.connect(this)
        fontEvents.subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
            override fun selectionChanged(event: FileEditorManagerEvent) = refreshEditorFonts()
        })
        ApplicationManager.getApplication().messageBus.connect(this).subscribe(EditorColorsManager.TOPIC, object : EditorColorsListener {
            override fun globalSchemeChange(scheme: EditorColorsScheme?) = refreshEditorFonts()
        })
        (EditorFactory.getInstance().eventMulticaster as? EditorEventMulticasterEx)?.addPropertyChangeListener({ event ->
            if ((event.propertyName == EditorEx.PROP_FONT_SIZE_2D || event.propertyName == EditorEx.PROP_FONT_SIZE) &&
                event.source === FileEditorManager.getInstance(project).selectedTextEditor) refreshEditorFonts()
        }, this)
        sessions.addActionListener {
            if (!refreshing) {
                manualSelection = sessions.selectedItem as? LocalInvocationClient
                manualSelection?.let { PropertiesComponent.getInstance(project).setValue(preferenceKey, it.name) }
            }
            updateControls()
        }
        // 首次启动的运行描述符可能晚于 processStarted 注册，展开列表时再对齐一次。
        sessions.addPopupMenuListener(object : PopupMenuListener {
            override fun popupMenuWillBecomeVisible(event: PopupMenuEvent) = refreshSessions()
            override fun popupMenuWillBecomeInvisible(event: PopupMenuEvent) = Unit
            override fun popupMenuCanceled(event: PopupMenuEvent) = Unit
        })
        runButton.addActionListener { invoke() }
        generateButton.addActionListener { generateArguments() }
        val controls = JBPanel<JBPanel<*>>(BorderLayout(JBUI.scale(8), 0)).apply {
            add(JBLabel("本地服务").apply { labelFor = sessions }, BorderLayout.WEST)
            add(sessions, BorderLayout.CENTER)
            // 两个按钮与服务下拉框共享行高，避免默认 FlowLayout 的上下留白撑高下拉框。
            add(JBPanel<JBPanel<*>>(BorderLayout(JBUI.scale(8), 0)).apply {
                if (method.parameters.isNotEmpty()) add(generateButton, BorderLayout.WEST)
                add(runButton, BorderLayout.CENTER)
            }, BorderLayout.EAST)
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
        updateControls()
        sessionTimer.start()
    }

    /** 每页保留独立输入控件，调用时读取当前选项或文本。 */
    private data class Input(val text: () -> String, val write: (String) -> Unit, val read: () -> JsonElement)

    private fun addParameterTab(parameter: JavaMethodTarget.Parameter): Input {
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
            return Input({ choices.selectedItem as String }, { choices.selectedItem = it }) {
                val choice = choices.selectedItem as String
                if (choice == "null") JsonNull.INSTANCE else JsonPrimitive(choice)
            }
        }
        val field = textEditor(parameter.initialText)
        parameterTabs.addTab(parameter.name, null, field, title)
        return Input({ field.text }, { field.text = it }) { parameter.value(field.text) }
    }

    /** 所有生成值先通过本地校验，再一次性填入。等待期间的手动编辑优先保留。 */
    private fun generateArguments() {
        val profile = AiProfile.current() ?: run { status.text = "请先在左侧设置中获取模型并保存。"; return }
        val original = argumentValues.map { it.text() }
        generating = true
        updateControls()
        ApplicationManager.getApplication().executeOnPooledThread {
            val generated = runCatching {
                val key = AiProfile.password(profile.base) ?: error("请在设置中填写 API Key 并保存。")
                val values = AiParameters.generate(profile, method, key)
                method.parameters.map { parameter ->
                    val value = values.get(parameter.name)
                    val text = when {
                        parameter.enumConstants != null -> {
                            require(value.isJsonNull || (value.isJsonPrimitive && value.asJsonPrimitive.isString && value.asString in parameter.enumConstants)) { "${parameter.name} 需要有效枚举值。" }
                            if (value.isJsonNull) "null" else value.asString
                        }
                        parameter.raw in setOf("java.lang.String", "java.lang.Character", "char") -> {
                            require(value.isJsonPrimitive && value.asJsonPrimitive.isString) { "${parameter.name} 需要字符串。" }
                            value.asString
                        }
                        else -> formatResult(value)
                    }
                    if (parameter.enumConstants == null) parameter.value(text)
                    text
                }
            }
            onUi {
                generating = false
                updateControls()
                generated.fold({ texts ->
                    if (argumentValues.map { it.text() } == original) {
                        texts.forEachIndexed { index, text -> argumentValues[index].write(text) }
                        status.text = "参数已生成，可编辑后调用。"
                    } else status.text = "参数已被编辑，已保留当前输入。"
                }) { status.text = it.message ?: "生成参数失败。" }
            }
        }
    }

    /** 每个参数保留独立文档，切换页签时保留尚未提交的输入。 */
    private fun textEditor(initial: String, viewer: Boolean = false) = EditorTextField(
        initial, project, FileTypeManager.getInstance().getFileTypeByExtension("json")
    ).apply {
        setOneLineMode(false)
        isViewer = viewer
        // 使用代码编辑器的字体族、连字和回退字体，避免继承 Swing 表单字体。
        setFontInheritedFromLAF(false)
        addSettingsProvider { editor ->
            editor.settings.isLineNumbersShown = true
            // 保留 JSON 的原始行，长行和多行分别由编辑器自身的横向、纵向滚动条承载。
            editor.settings.isUseSoftWraps = false
            editor.scrollPane.horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED
            editor.scrollPane.verticalScrollBarPolicy = JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED
            syncEditorSize(editor)
        }
        setDisposedWith(this@JavaInvocationPanel)
        jsonFields.add(this)
    }

    /** 项目内选中的源码编辑器可能有独立缩放，保留小数字号以匹配高 DPI 显示。 */
    private fun syncEditorSize(editor: EditorEx) {
        val source = FileEditorManager.getInstance(project).selectedTextEditor ?: return
        val size = source.colorsScheme.editorFontSize2D
        if (editor.colorsScheme.editorFontSize2D != size) editor.setFontSize(size)
    }

    /** 等 IDEA 应用新的字体配置后刷新已创建的输入区和返回区；其余页签在创建时同步。 */
    private fun refreshEditorFonts() = onUi {
        jsonFields.forEach { field -> field.getEditor(false)?.let(::syncEditorSize) }
    }

    /** 刷新当前项目的服务列表，进程仍然存活时保留用户原先选中的服务。 */
    private fun refreshSessions() {
        val available = LocalInvocationClient.sessions(project)
        val remembered = PropertiesComponent.getInstance(project).getValue(preferenceKey)
        val moduleMatches = available.filter { method.moduleName in it.modules }
        val candidates = moduleMatches.ifEmpty { available }
        val selected = manualSelection?.takeIf(available::contains)
            ?: candidates.singleOrNull { it.name == remembered }
            ?: candidates.singleOrNull()
            ?: candidates.singleOrNull { it.hasSpringSession() || (method.isPublic && it.hasRuntimeSession()) }
        if ((0 until sessions.itemCount).map(sessions::getItemAt) == available && sessions.selectedItem == selected) return
        refreshing = true
        try {
            sessions.model = DefaultComboBoxModel(available.toTypedArray())
            sessions.selectedItem = selected
        } finally {
            refreshing = false
        }
        updateControls()
    }

    /** 根据调用状态更新控件，提前告知非公开方法所需的调试上下文。 */
    private fun updateControls() {
        generateButton.isEnabled = !invoking && !generating
        runButton.isEnabled = !invoking && !generating && sessions.selectedItem != null
        sessions.isEnabled = !invoking
        status.text = when {
            generating -> "AI 正在生成参数…"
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
                arguments.add(argumentValues[index].read())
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
            try {
                // 只在服务明确返回“方法未找到”时回退，业务异常和超时不能触发重复执行。
                var reason = "所选服务尚未建立本地调用连接。请通过 IDEA 重新启动服务。"
                val registered = if (method.isPublic && session.hasRuntimeSession()) session.invoke(method.key, arguments, false) {
                    reason = "所选服务未登记此方法。\n$it"
                } else null
                val value = registered ?: if (session.hasSpringSession()) session.invoke(method.key, arguments, true) {
                    reason = "Spring 调用失败：$it"
                } else null
                if (value != null) finishInvocation(formatResult(value))
                else onUi { invokeInDebugger(session, arguments, reason) }
            } catch (timeout: SocketTimeoutException) {
                finishInvocation("等待结果超时，服务可能仍在执行。")
            } catch (error: Exception) {
                finishInvocation(error.message ?: error.javaClass.simpleName)
            }
        }
    }

    /** 使用选中进程的调试上下文执行未绑定到本地组件的方法。 */
    private fun invokeInDebugger(session: LocalInvocationClient, arguments: JsonArray, reason: String) {
        try {
            DebugInvocationClient.invoke(project, session, method, arguments)
                .orTimeout(30, TimeUnit.SECONDS)
                .whenComplete { value, error ->
                    val message = when (error) {
                        null -> formatResult(value)
                        is TimeoutException -> "等待调试器返回结果超时，方法可能仍在执行。"
                        else -> error.message ?: error.javaClass.simpleName
                    }
                    finishInvocation(message)
                }
        } catch (error: Exception) {
            // 调试上下文不可用时，优先展示此前服务端给出的直接调用失败原因。
            finishInvocation("$reason\n${error.message ?: error.javaClass.simpleName}")
        }
    }

    /** 两条调用路径共用返回值的 JSON 格式。 */
    private fun formatResult(value: JsonElement): String =
        GsonBuilder().serializeNulls().setPrettyPrinting().disableHtmlEscaping().create().toJson(value)

    /** 在界面线程上恢复控件，避免调试器或 HTTP 工作线程直接改动编辑器。 */
    private fun finishInvocation(message: String) = onUi {
        invoking = false
        result.text = message
        refreshSessions()
        updateControls()
    }

    /** 忽略关闭页签后到达的服务通知或调用结果。 */
    private fun onUi(action: () -> Unit) {
        ApplicationManager.getApplication().invokeLater { if (!disposed && !project.isDisposed) action() }
    }

    override fun dispose() {
        disposed = true
        sessionTimer.stop()
    }
}
