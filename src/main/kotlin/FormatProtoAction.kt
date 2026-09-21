package com.LazeroX

import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.components.service
import com.intellij.openapi.wm.ToolWindowManager

/**
 * 响应十六进制 Proto 数据格式化快捷键。
 *
 * 当前选区会按无 schema 的 Protobuf wire format 解析，并把可读字段结构写入现有工具窗。
 */
internal class FormatProtoAction : AnAction() {
    /**
     * 仅在存在项目上下文时启用动作，因为格式化结果需要写入项目级工具窗。
     *
     * @param event IDEA 动作系统提供的当前上下文
     */
    override fun update(event: AnActionEvent) {
        event.presentation.isEnabled = event.project != null
    }

    /**
     * 格式化当前焦点组件中选中的十六进制 Proto 数据，并展示右侧工具窗。
     *
     * @param event IDEA 动作系统提供的项目和选区上下文
     */
    override fun actionPerformed(event: AnActionEvent) {
        // 没有项目时 update 已禁用动作；保留空值检查可以兼容由代码直接触发动作的场景。
        val project = event.project ?: return
        val selectedText = SelectedTextReader.getSelectedText(event)

        if (!selectedText.isNullOrBlank()) {
            // 只有解析成功才覆盖工具窗；失败时保留原结果，避免写入无业务价值的错误提示。
            ProtoFormatter.format(selectedText)?.let { formattedProto ->
                project.service<JsonToolWindowService>().setFormattedText(formattedProto)
            }
        }

        // 即使没有有效选区也打开工具窗，行为与 Alt+K 一致，用户可以继续查看或编辑旧内容。
        ToolWindowManager.getInstance(project)
            .getToolWindow(JsonToolWindowService.TOOL_WINDOW_ID)
            ?.show(null)
    }
}
