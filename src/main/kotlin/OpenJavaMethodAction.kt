package com.LazeroX

import com.intellij.ide.highlighter.JavaFileType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.psi.PsiMethod
import com.intellij.psi.util.PsiTreeUtil

/** 在 Java 编辑器的右键菜单中打开当前方法的调用页。 */
internal class OpenJavaMethodAction : AnAction() {
    /** 方法定位依赖 PSI，菜单刷新在后台读操作中完成。 */
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    /** 只在具名类的方法声明或方法体内提供调用入口。 */
    override fun update(event: AnActionEvent) {
        event.presentation.isEnabledAndVisible = findMethod(event) != null
    }

    /** 提取声明信息后交给工具窗，调用页无需长期持有 PSI 元素。 */
    override fun actionPerformed(event: AnActionEvent) {
        val project = event.project ?: return
        val target = ReadAction.compute<JavaMethodTarget?, RuntimeException> {
            findMethod(event)?.let(JavaMethodTarget::from)
        } ?: return
        JetToolsWindow.show(project, focus = true) { showInvocation(target) }
    }

    /** 从当前选区起点或光标定位最内层方法，排除构造器与没有可解析类名的声明。 */
    private fun findMethod(event: AnActionEvent): PsiMethod? {
        val editor = event.getData(CommonDataKeys.EDITOR) ?: return null
        val file = event.getData(CommonDataKeys.PSI_FILE) ?: return null
        val virtualFile = file.virtualFile ?: return null
        if (file.fileType != JavaFileType.INSTANCE ||
            !ProjectFileIndex.getInstance(file.project).isInSourceContent(virtualFile)
        ) return null
        val caret = editor.caretModel.primaryCaret
        val offset = if (caret.hasSelection()) caret.selectionStart else caret.offset
        val element = file.findElementAt(offset) ?: return null
        val method = PsiTreeUtil.getParentOfType(element, PsiMethod::class.java, false) ?: return null
        return method.takeIf { !it.isConstructor && it.containingClass?.qualifiedName != null }
    }
}
