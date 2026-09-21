package com.LazeroX

import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.components.service
import com.intellij.openapi.wm.ToolWindowManager

/**
 * 响应 JSON 格式化快捷键。
 *
 * 读取代码编辑器、运行控制台或终端日志中的选中文本，格式化后输出到右侧工具窗。
 * 终端组件通过 IDEA 通用复制接口提供选区，因此不依赖具体终端实现。
 */
internal class FormatJsonAction : AnAction() {
    /**
     * 仅在存在项目上下文时启用动作，因为工具窗状态按项目保存。
     *
     * @param event IDEA 动作系统提供的当前上下文
     */
    override fun update(event: AnActionEvent) {
        event.presentation.isEnabled = event.project != null
    }

    /**
     * 格式化当前焦点组件中的选中文本，并将结果输出到 JSON 工具窗。
     *
     * @param event IDEA 动作系统提供的项目和编辑器上下文
     */
    override fun actionPerformed(event: AnActionEvent) {
        // 没有项目时 update 已禁用动作；此处仍安全返回以防动作被代码直接调用。
        val project = event.project ?: return
        val jsonToolWindowService = project.service<JsonToolWindowService>()
        // JSON 与 Proto 快捷键复用同一选区读取入口，确保终端和控制台中的行为一致。
        val selectedText = SelectedTextReader.getSelectedText(event)

        if (!selectedText.isNullOrBlank()) {
            // 选区先经过 JSON 语法校验，只有合法 JSON 才覆盖工具窗中的旧结果。
            when (val result = JsonFormatter.format(selectedText)) {
                is JsonFormatResult.Success -> jsonToolWindowService.setFormattedText(result.formattedJson)
                // 格式化失败时保留工具窗中的旧 JSON，不再显示顶部或底部提示。
                is JsonFormatResult.Failure -> Unit
            }
        }

        // 无论是否存在有效选区都显示工具窗，方便用户继续在输入框内粘贴或编辑 JSON。
        ToolWindowManager.getInstance(project)
            .getToolWindow(JsonToolWindowService.TOOL_WINDOW_ID)
            ?.show(null)
    }
}
