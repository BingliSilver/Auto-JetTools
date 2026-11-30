package com.LazeroX

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.GridLayout
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.DefaultComboBoxModel
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JPasswordField
import javax.swing.JScrollPane
import javax.swing.JSeparator
import javax.swing.Scrollable
import javax.swing.SwingConstants
import java.awt.Rectangle
import javax.swing.event.DocumentEvent

/** 配置编辑与网络请求分开，只有当前地址和密钥验证成功后才能保存模型。 */
internal class AiSettingsPanel(private val project: Project) : JPanel(BorderLayout()) {
    private var saved = AiProfile.current()
    private val base = JBTextField(saved?.base.orEmpty())
    private val key = JPasswordField()
    private val models = ComboBox<String>()
    private val effort = ComboBox<String>()
    private var catalog: Map<String, List<String>> = emptyMap()
    private val refresh = JButton("获取模型")
    private val save = JButton("保存设置")
    private val status = JBLabel()

    init {
        effort.isEnabled = false
        models.addActionListener { updateCapabilities() }
        val modelRow = JPanel(BorderLayout(JBUI.scale(8), 0)).apply {
            add(models, BorderLayout.CENTER)
            add(refresh, BorderLayout.LINE_END)
        }
        val footer = JPanel(BorderLayout(JBUI.scale(10), 0)).apply {
            border = JBUI.Borders.emptyTop(12)
            add(status, BorderLayout.CENTER)
            add(save, BorderLayout.LINE_END)
        }
        // 字段标签放在控件上方，窄工具窗也能把整行宽度留给地址和模型名。
        val form = JPanel().apply {
            layout = GridLayout(0, 1, 0, JBUI.scale(12))
            add(labeledField("Base URL", base))
            add(labeledField("API Key", key))
            add(labeledField("模型", models, modelRow))
            add(labeledField("推理程度", effort))
        }
        val content = JPanel(BorderLayout()).apply {
            border = JBUI.Borders.empty(16, 20)
            add(form, BorderLayout.CENTER)
            add(JPanel(BorderLayout()).apply {
                border = JBUI.Borders.emptyTop(16)
                add(JSeparator(), BorderLayout.NORTH)
                add(footer, BorderLayout.CENTER)
            }, BorderLayout.SOUTH)
            // 宽窗口限制表单行长，缩窄时允许输入框随可用空间收缩。
            minimumSize = Dimension(0, preferredSize.height)
            maximumSize = Dimension(JBUI.scale(600), preferredSize.height)
            preferredSize = maximumSize
        }
        val row = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.X_AXIS)
            add(content)
            add(Box.createHorizontalGlue())
        }
        val viewport = object : JPanel(BorderLayout()), Scrollable {
            override fun getPreferredScrollableViewportSize() = preferredSize
            override fun getScrollableTracksViewportWidth() = true
            override fun getScrollableTracksViewportHeight() = false
            override fun getScrollableUnitIncrement(rect: Rectangle, orientation: Int, direction: Int) = JBUI.scale(16)
            override fun getScrollableBlockIncrement(rect: Rectangle, orientation: Int, direction: Int) =
                if (orientation == SwingConstants.VERTICAL) rect.height else rect.width
        }.apply { add(row, BorderLayout.NORTH) }
        status.addPropertyChangeListener("text") { status.toolTipText = status.text }
        add(JBScrollPane(viewport, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER).apply {
            border = JBUI.Borders.empty()
        }, BorderLayout.CENTER)
        val invalidate = object : DocumentAdapter() {
            override fun textChanged(event: DocumentEvent) {
                models.removeAllItems()
                save.isEnabled = false
                status.text = "填写地址和密钥后获取模型。"
            }
        }
        base.document.addDocumentListener(invalidate)
        key.document.addDocumentListener(invalidate)
        refresh.addActionListener { fetchModels() }
        save.addActionListener {
            val model = models.selectedItem as String
            val profile = AiProfile(AiParameters.endpoint(base.text), model, effort.selectedItem as? String, catalog[model])
            val secret = String(key.password).trim()
            background("正在保存…", { AiProfile.save(profile, secret) }) { saved = profile; status.text = "设置已保存。" }
        }
        save.isEnabled = false
        saved?.let { profile ->
            background("正在读取设置…", { AiProfile.password(profile.base) }) { secret ->
                key.text = secret.orEmpty()
                if (!secret.isNullOrBlank()) fetchModels()
            }
        }
    }

    /** 保留标签与实际输入控件的关联，即使该行还包含获取模型按钮。 */
    private fun labeledField(title: String, input: JComponent, row: JComponent = input) =
        JPanel(BorderLayout(0, JBUI.scale(4))).apply {
            add(JBLabel(title).apply { labelFor = input }, BorderLayout.NORTH)
            add(row, BorderLayout.CENTER)
        }

    /** 锁定当前输入直到请求完成，避免旧地址的响应覆盖新凭据对应的模型。 */
    private fun fetchModels() {
        val endpoint = try { AiParameters.endpoint(base.text) } catch (error: Exception) {
            status.text = "Base URL 无效。"
            return
        }
        val secret = String(key.password).trim()
        if (secret.isEmpty()) { status.text = "请填写 API Key。"; return }
        val previous = models.selectedItem ?: saved?.takeIf { it.base == endpoint }?.model
        val previousEffort = effort.selectedItem
        background("正在获取模型…", { AiParameters.models(endpoint, secret) }) { fetched ->
            val ids = fetched.keys.toList()
            val selection = if (previous in fetched) previous else ids.first()
            catalog = fetched
            // 常规刷新通常返回相同列表，保留已显示的下拉框模型，避免先清空再触发空白重绘。
            if (ids != (0 until models.itemCount).map(models::getItemAt)) {
                models.model = DefaultComboBoxModel(ids.toTypedArray()).apply { selectedItem = selection }
            } else if (models.selectedItem != selection) {
                models.selectedItem = selection
            }
            updateCapabilities()
            if (previous == models.selectedItem && previousEffort in catalog[previous].orEmpty()) effort.selectedItem = previousEffort
            save.isEnabled = true
            status.text = "已获取 ${catalog.size} 个模型。"
        }
    }

    /** 每次切换模型都重新绑定该模型声明的等级，保留仍有效的已保存选择。 */
    private fun updateCapabilities() {
        val levels = catalog[models.selectedItem].orEmpty()
        effort.model = DefaultComboBoxModel(levels.toTypedArray())
        val previous = saved?.takeIf { it.model == models.selectedItem && it.base == runCatching { AiParameters.endpoint(base.text) }.getOrNull() }?.effort
        if (previous in levels) effort.selectedItem = previous
        effort.isEnabled = levels.isNotEmpty()
        effort.toolTipText = if (levels.isEmpty()) "使用服务默认推理程度" else null
    }

    private fun <T> background(message: String, task: () -> T, done: (T) -> Unit) {
        val controls = listOf(base, key, refresh, models, effort, save)
        controls.forEach { it.isEnabled = false }
        status.text = message
        val app = ApplicationManager.getApplication()
        app.executeOnPooledThread {
            val result = runCatching(task)
            app.invokeLater {
                if (project.isDisposed) return@invokeLater
                controls.forEach { it.isEnabled = true }
                effort.isEnabled = effort.itemCount > 0
                save.isEnabled = models.itemCount > 0
                result.fold(done) { status.text = it.message ?: "AI 配置操作失败。" }
            }
        }
    }
}
