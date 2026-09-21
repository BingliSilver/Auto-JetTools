package com.LazeroX

import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.ide.CopyPasteManager
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection

/**
 * 统一读取 IDEA 各类可选择文本组件中的当前选区。
 *
 * 代码编辑器和部分控制台会直接暴露 Editor，传统终端则只提供 CopyProvider。
 * JSON 与 Proto 快捷键共用此入口，可以保证两种格式化操作支持相同的使用场景。
 */
internal object SelectedTextReader {
    /**
     * 获取当前代码编辑器、运行控制台或终端中的选中文本。
     *
     * @param event IDEA 动作系统提供的数据上下文
     * @return 当前选中的文本；没有有效选区时返回 null
     */
    fun getSelectedText(event: AnActionEvent): String? {
        // 代码编辑器和基于 Editor 实现的控制台可以直接读取选区，无需触碰系统剪贴板。
        val editorSelectedText = event.getData(CommonDataKeys.EDITOR)
            ?.selectionModel
            ?.selectedText
        if (!editorSelectedText.isNullOrBlank()) {
            return editorSelectedText
        }

        // 传统终端不一定暴露 Editor，但会通过 CopyProvider 提供与 IDEA“复制”动作相同的选区内容。
        val copyProvider = event.getData(PlatformDataKeys.COPY_PROVIDER) ?: return null
        if (!copyProvider.isCopyEnabled(event.dataContext)) {
            return null
        }

        val copyPasteManager = CopyPasteManager.getInstance()
        // 读取前保存原剪贴板对象，确保格式化快捷键不会破坏用户之前复制的内容。
        val previousClipboardContent = copyPasteManager.contents

        return try {
            // IDEA 的复制提供器会同步写入当前选区，适用于终端、控制台等非 Editor 组件。
            copyProvider.performCopy(event.dataContext)
            copyPasteManager.getContents<String>(DataFlavor.stringFlavor)
        } finally {
            // 恢复快捷键执行前的内容；原剪贴板为空时恢复为空字符串，避免选区文本残留在剪贴板。
            copyPasteManager.setContents(previousClipboardContent ?: StringSelection(""))
        }
    }
}
