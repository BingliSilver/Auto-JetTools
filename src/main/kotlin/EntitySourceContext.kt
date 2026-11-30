package com.LazeroX

import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiArrayType
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiClassType
import com.intellij.psi.PsiCompiledElement
import com.intellij.psi.PsiModifier
import com.intellij.psi.PsiType
import com.intellij.psi.PsiTypeParameter
import com.intellij.psi.PsiWildcardType

/** 从方法的实际参数类型追踪实体源码，保留字段注解、注释、构造器及类型关系。 */
internal object EntitySourceContext {
    fun collect(target: JavaMethodTarget): String = ReadAction.compute<String, RuntimeException> {
        val method = target.sourceMethod.element ?: error("方法已移动或删除，请从源码重新打开调用页。")
        val parameters = method.parameterList.parameters
        require(parameters.map { it.name } == target.parameters.map { it.name } &&
            parameters.map { it.type.presentableText } == target.parameters.map { it.displayType }) {
            "方法参数已变化，请关闭调用页并从源码重新打开。"
        }
        val pending = ArrayDeque<PsiType>()
        parameters.forEach { pending.add(it.type) }
        val visited = mutableSetOf<PsiClass>()
        val declarations = linkedMapOf<PsiClass, String>()
        while (pending.isNotEmpty()) {
            ProgressManager.checkCanceled()
            when (val type = pending.removeFirst()) {
                is PsiArrayType -> pending.add(type.componentType)
                is PsiWildcardType -> type.bound?.let(pending::add)
                is PsiClassType -> {
                    // 每次先展开实际泛型，确保 List<A>、List<B> 两种用法都能找到元素源码。
                    pending.addAll(type.parameters)
                    val resolved = type.resolve() ?: continue
                    val entity = resolved.navigationElement as? PsiClass ?: resolved
                    if (!visited.add(entity)) continue
                    if (entity is PsiTypeParameter) {
                        pending.addAll(entity.extendsListTypes)
                        continue
                    }
                    val name = entity.qualifiedName ?: continue
                    if (name.startsWith("java.") || name.startsWith("javax.") || name.startsWith("jdk.")) continue
                    val fields = entity.fields.filterNot {
                        it.hasModifierProperty(PsiModifier.STATIC) || it.hasModifierProperty(PsiModifier.TRANSIENT)
                    }
                    // 按声明遍历继承链和字段，递归实体遇到同一声明时自然终止。
                    pending.addAll(entity.superTypes)
                    fields.forEach { pending.add(it.type) }
                    entity.recordComponents.forEach { pending.add(it.type) }
                    val source = if (entity is PsiCompiledElement) {
                        "未附加源码，可解析字段：" + fields.joinToString { "${it.name}: ${it.type.canonicalText}" }
                    } else entity.text
                    declarations[entity] = "类型 $name\n$source"
                }
            }
        }
        buildString {
            parameters.forEach { appendLine("参数 ${it.name}: ${it.type.canonicalText}") }
            for ((entity, declaration) in declarations) {
                // 外部类源码本身已包含成员类，跳过重复正文，但仍保留其字段依赖的追踪结果。
                if (generateSequence(entity.containingClass) { it.containingClass }.none { it in declarations && it !is PsiCompiledElement }) {
                    appendLine(declaration)
                }
            }
        }
    }
}
