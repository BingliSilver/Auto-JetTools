package com.LazeroX

import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.components.service

/**
 * 处理工具窗顶部工具栏中的 Proto 格式化操作。
 */
internal class FormatCurrentProtoAction : AnAction() {
    /**
     * 仅在存在项目上下文时启用 Proto 格式化按钮。
     *
     * @param event IDEA 动作系统提供的当前上下文
     */
    override fun update(event: AnActionEvent) {
        event.presentation.isEnabled = event.project != null
    }

    /**
     * 将当前工具窗中的完整内容按十六进制 Protobuf wire 数据格式化。
     *
     * @param event IDEA 动作系统提供的项目上下文
     */
    override fun actionPerformed(event: AnActionEvent) {
        // 工具栏绑定到项目级工具窗，无项目时安全返回以兼容项目关闭过程。
        val project = event.project ?: return
        project.service<JsonToolWindowService>().formatCurrentProtoText()
    }
}
