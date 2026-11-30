package com.LazeroX

import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonPrimitive
import com.google.gson.Strictness
import com.intellij.psi.PsiArrayType
import com.intellij.codeInsight.AnnotationUtil
import com.intellij.psi.PsiClassType
import com.intellij.psi.PsiEnumConstant
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiModifier
import com.intellij.psi.PsiType
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.util.ClassUtil
import com.intellij.psi.util.TypeConversionUtil

/** 源码签名用于显示，二进制类名及擦除后的参数类型用于匹配服务登记的重载。 */
internal data class JavaMethodTarget(
    val owner: String,
    val name: String,
    val parameters: List<Parameter>,
    val isPublic: Boolean,
    val isStatic: Boolean,
    val returnsVoid: Boolean,
    val springService: Boolean,
    val sourceMethod: SmartPsiElementPointer<PsiMethod>
) {
    val key = "$owner#$name(${parameters.joinToString(",") { it.raw }})"
    val signature = "${owner.replace('$', '.')}.$name(${parameters.joinToString { "${it.displayType} ${it.name}" }})"

    data class Parameter(val name: String, val displayType: String, val raw: String, val enumConstants: List<String>?, val fields: List<String>) {
        val initialText: String get() = when (raw) {
            "boolean", "java.lang.Boolean" -> "false"
            "int", "short", "long", "double", "byte", "float", "java.lang.Integer", "java.lang.Long",
            "java.lang.Short", "java.lang.Double", "java.lang.Float", "java.lang.Byte" -> "0"
            "java.lang.String", "char", "java.lang.Character" -> ""
            else -> if (raw.endsWith("[]")) "[]" else "{}"
        }

        /** 字符串按原文传递；其他类型独立解析 JSON，错误可以定位到具体参数。 */
        fun value(text: String): JsonElement = when (raw) {
            "java.lang.String" -> JsonPrimitive(text)
            "char", "java.lang.Character" -> {
                require(text.length == 1) { "请输入一个字符" }
                JsonPrimitive(text)
            }
            else -> {
                require(text.isNotBlank()) { "请输入参数值" }
                val value = requireNotNull(json.fromJson(text, JsonElement::class.java)) { "请输入 JSON 值" }
                if (value.isJsonNull) {
                    require(raw !in primitiveTypes) { "基本类型不能填 null" }
                } else if (raw == "boolean" || raw == "java.lang.Boolean") {
                    require(value.isJsonPrimitive && value.asJsonPrimitive.isBoolean) { "请输入 true 或 false" }
                } else if (raw in numberTypes) {
                    require(value.isJsonPrimitive && value.asJsonPrimitive.isNumber) { "请输入数字" }
                    val number = value.asString
                    val inRange = when (raw) {
                        "byte", "java.lang.Byte" -> number.toByteOrNull() != null
                        "short", "java.lang.Short" -> number.toShortOrNull() != null
                        "int", "java.lang.Integer" -> number.toIntOrNull() != null
                        "long", "java.lang.Long" -> number.toLongOrNull() != null
                        "float", "java.lang.Float" -> number.toFloatOrNull()?.isFinite() == true
                        else -> number.toDoubleOrNull()?.isFinite() == true
                    }
                    require(inRange) { "数值超出范围或与参数类型不符" }
                } else if (raw.endsWith("[]")) {
                    require(value.isJsonArray) { "请输入 JSON 数组" }
                }
                value
            }
        }
    }

    companion object {
        private val json = GsonBuilder().setStrictness(Strictness.STRICT).create()
        private val primitiveTypes = setOf("byte", "short", "int", "long", "float", "double", "boolean", "char")
        private val numberTypes = primitiveTypes - setOf("boolean", "char") + setOf(
            "java.lang.Byte", "java.lang.Short", "java.lang.Integer", "java.lang.Long", "java.lang.Float", "java.lang.Double"
        )

        /** 在 IDEA 读操作中复制方法签名，避免后台请求长期持有 PSI。 */
        fun from(method: PsiMethod): JavaMethodTarget? {
            val owner = method.containingClass?.let(ClassUtil::getJVMClassName) ?: return null
            val parameters = method.parameterList.parameters.map { parameter ->
                val type = parameter.type
                // 按当前项目的引用解析枚举，过滤掉枚举内的普通字段，保留常量的声明顺序。
                val declaration = (type as? PsiClassType)?.resolve()
                val enumConstants = declaration?.takeIf { it.isEnum }
                    ?.fields?.filterIsInstance<PsiEnumConstant>()?.map { it.name }
                // 保留字段摘要，与点击生成时读取的实体源码一起提供给模型。
                val fields = declaration?.takeIf { !it.isEnum && it.qualifiedName?.startsWith("java.") == false }
                    ?.allFields?.filterNot { it.hasModifierProperty(PsiModifier.STATIC) || it.hasModifierProperty(PsiModifier.TRANSIENT) }
                    ?.map { "${it.name}: ${it.type.presentableText}" }.orEmpty()
                Parameter(parameter.name, type.presentableText, binaryType(TypeConversionUtil.erasure(type)), enumConstants, fields)
            }
            return JavaMethodTarget(
                owner, method.name, parameters, method.hasModifierProperty(PsiModifier.PUBLIC),
                method.hasModifierProperty(PsiModifier.STATIC), method.returnType == PsiType.VOID,
                method.containingClass?.let { AnnotationUtil.isAnnotated(it, "org.springframework.stereotype.Service", 0) } == true,
                SmartPointerManager.createPointer(method)
            )
        }

        /** 生成与 Class.getTypeName 一致的内部类和数组名，包括可变参数。 */
        private fun binaryType(type: PsiType): String = when (type) {
            is PsiArrayType -> binaryType(type.componentType) + "[]"
            is PsiClassType -> type.resolve()?.let(ClassUtil::getJVMClassName) ?: type.getCanonicalText(false)
            else -> type.getCanonicalText(false)
        }
    }
}
