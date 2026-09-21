package com.LazeroX

import com.google.protobuf.CodedInputStream
import com.google.protobuf.WireFormat
import java.io.IOException
import java.nio.charset.StandardCharsets

/**
 * 提供无 schema 的十六进制 Protobuf wire 数据格式化能力。
 *
 * 输出格式与参考实现保持一致：整数、字符串、嵌套消息和原始字节分别使用
 * `i`、`s`、`pb`、`b` 标记，重复字段从第二次出现开始附加序号。
 */
internal object ProtoFormatter {
    /**
     * 保存解析后的单个 Protobuf 字段，供解析阶段与输出阶段之间传递结构信息。
     *
     * @property fieldNumber wire tag 中记录的字段编号
     * @property level 字段所在的嵌套层级，顶层从 1 开始
     * @property type 输出使用的字段类型缩写
     * @property value 整数或字符串字段的可读值
     * @property nestedFields 嵌套 Protobuf 消息中解析出的子字段
     */
    private data class ProtocolField(
        val fieldNumber: Int,
        val level: Int,
        val type: String,
        val value: String? = null,
        val nestedFields: List<ProtocolField>? = null
    )

    /**
     * 将十六进制 Protobuf 数据转换为可读字段列表。
     *
     * 输入会先移除普通空格，并允许完整内容前后包一层英文双引号；十六进制位数为奇数时
     * 在最前面补 0，与参考 `hexToBytes` 的行为一致。
     *
     * @param sourceHex 编辑器、控制台或终端中选中的十六进制文本
     * @return 格式化后的字段结构；输入无效或没有字段时返回 null
     */
    fun format(sourceHex: String): String? {
        return try {
            // 先删除半角空格，再移除一组成对双引号，使日志中的 `"08 01"` 可以直接格式化。
            val normalizedHex = sourceHex.replace(" ", "").removeSurrounding("\"")
            val bytes = decodeHex(normalizedHex)
            val fields = mutableListOf<ProtocolField>()

            // 从顶层开始按 wire tag 顺序解析，字段顺序与原始报文保持一致。
            parseProtocolBuffer(CodedInputStream.newInstance(bytes), fields, level = 1)

            val result = StringBuilder()
            val fieldCountMap = mutableMapOf<String, Int>()
            fields.forEach { field ->
                // 顶层字段共享计数器，用于为同号重复字段生成 `(1)`、`(2)` 等后缀。
                formatField(result, field, prefix = "", fieldCountMap)
            }

            // 空字节数组不会生成字段，返回 null 让调用方保留用户尚未格式化的原始内容。
            result.toString().takeIf { formatted -> formatted.isNotBlank() }
        } catch (_: IOException) {
            // 截断、非法 tag 或长度越界都表示当前选区不是完整的 Protobuf wire 数据。
            null
        } catch (_: IllegalArgumentException) {
            // 非十六进制字符等输入错误属于正常交互，不向 IDEA 错误日志写入无意义堆栈。
            null
        }
    }

    /**
     * 将十六进制字符串转换为字节数组。
     *
     * @param sourceHex 已移除普通空格的十六进制字符串
     * @return 与输入内容对应的字节数组
     * @throws IllegalArgumentException 输入包含非十六进制字符时抛出
     */
    private fun decodeHex(sourceHex: String): ByteArray {
        // 奇数位输入在高位补零，例如 `8` 按 `08` 解析，保持与参考实现一致。
        val evenLengthHex = if (sourceHex.length % 2 == 0) sourceHex else "0$sourceHex"
        return ByteArray(evenLengthHex.length / 2) { byteIndex ->
            val characterIndex = byteIndex * 2
            // 每两个字符独立转为 0..255，再截取为有符号 Byte；底层二进制位不会发生变化。
            evenLengthHex.substring(characterIndex, characterIndex + 2).toInt(16).toByte()
        }
    }

    /**
     * 依次读取当前消息中的字段，并保留原始字段顺序。
     *
     * @param input 当前消息对应的 Protobuf 编码输入流
     * @param fields 接收当前层解析结果的列表
     * @param level 当前消息的嵌套层级，顶层为 1
     * @throws IOException wire 数据截断或字段编码非法时抛出
     */
    private fun parseProtocolBuffer(
        input: CodedInputStream,
        fields: MutableList<ProtocolField>,
        level: Int
    ) {
        while (!input.isAtEnd) {
            val tag = input.readTag()
            if (tag == 0) {
                break
            }

            val fieldNumber = WireFormat.getTagFieldNumber(tag)
            val wireType = WireFormat.getTagWireType(tag)
            val field = when (wireType) {
                WireFormat.WIRETYPE_VARINT -> {
                    // 无 schema 时无法区分 int、bool 与 enum，统一按参考实现读取为十进制整数。
                    ProtocolField(fieldNumber, level, type = "i", value = input.readInt64().toString())
                }

                WireFormat.WIRETYPE_LENGTH_DELIMITED -> {
                    // length-delimited 可能是 UTF-8 字符串、嵌套消息或无法展示的原始字节。
                    parseLengthDelimitedField(input.readByteArray(), fieldNumber, level)
                }

                WireFormat.WIRETYPE_FIXED64 -> {
                    // 无 schema 时 fixed64 也按整数展示，避免擅自解释为 double 等业务类型。
                    ProtocolField(fieldNumber, level, type = "i", value = input.readFixed64().toString())
                }

                WireFormat.WIRETYPE_FIXED32 -> {
                    // 无 schema 时 fixed32 同样按参考实现的有符号十进制文本展示。
                    ProtocolField(fieldNumber, level, type = "i", value = input.readFixed32().toString())
                }

                else -> {
                    // group 等参考实现未展示的 wire type 交给 protobuf 库安全跳过。
                    input.skipField(tag)
                    null
                }
            }

            // 只有已识别且完成读取的字段才进入最终输出列表。
            if (field != null) {
                fields.add(field)
            }
        }
    }

    /**
     * 按参考实现的优先级解释 length-delimited 字段。
     *
     * @param bytes 字段携带的原始字节
     * @param fieldNumber 当前字段编号
     * @param level 当前字段嵌套层级
     * @return 已判断为字符串、嵌套消息或原始字节的字段
     */
    private fun parseLengthDelimitedField(bytes: ByteArray, fieldNumber: Int, level: Int): ProtocolField {
        val decodedText = String(bytes, StandardCharsets.UTF_8)
        if (decodedText.isNotEmpty() && isPrintableString(decodedText)) {
            // 可打印文本优先按字符串展示，换行、回车与制表符会在输出阶段转义。
            return ProtocolField(fieldNumber, level, type = "s", value = decodedText)
        }

        if (bytes.isNotEmpty() && hasValidProtobufStructure(bytes)) {
            return try {
                val nestedFields = mutableListOf<ProtocolField>()
                // 校验流已消耗完毕，因此使用新输入流执行真正解析并保留全部嵌套字段。
                parseProtocolBuffer(CodedInputStream.newInstance(bytes), nestedFields, level + 1)
                ProtocolField(fieldNumber, level, type = "pb", nestedFields = nestedFields)
            } catch (_: Exception) {
                // 二次解析失败时不能输出不完整结构，回退为参考实现中的原始字节占位。
                ProtocolField(fieldNumber, level, type = "b", value = "")
            }
        }

        // 参考输出不展开原始字节内容，仅使用 b 类型标记字段存在。
        return ProtocolField(fieldNumber, level, type = "b", value = "")
    }

    /**
     * 检查字节数组能否完整按支持的 Protobuf wire type 读取。
     *
     * @param bytes 待判断的 length-delimited 字段内容
     * @return 所有字段均可完整读取时返回 true，否则返回 false
     */
    private fun hasValidProtobufStructure(bytes: ByteArray): Boolean {
        return try {
            val input = CodedInputStream.newInstance(bytes)
            while (!input.isAtEnd) {
                val tag = input.readTag()
                if (tag == 0) {
                    break
                }

                when (WireFormat.getTagWireType(tag)) {
                    WireFormat.WIRETYPE_VARINT -> input.readInt64()
                    WireFormat.WIRETYPE_LENGTH_DELIMITED -> input.readByteArray()
                    WireFormat.WIRETYPE_FIXED64 -> input.readFixed64()
                    WireFormat.WIRETYPE_FIXED32 -> input.readFixed32()
                    // 参考实现只承认以上四种 wire type，其他类型不能作为嵌套消息处理。
                    else -> return false
                }
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 把字段及其嵌套内容追加为参考实现使用的多行文本格式。
     *
     * @param result 接收格式化文本的构建器
     * @param field 当前需要输出的字段
     * @param prefix 父字段编号组成的引用前缀
     * @param fieldCountMap 当前消息层级的重复字段计数器
     */
    private fun formatField(
        result: StringBuilder,
        field: ProtocolField,
        prefix: String,
        fieldCountMap: MutableMap<String, Int>
    ) {
        val indent = "  ".repeat(field.level - 1)
        // 计数键包含完整父路径，确保不同嵌套消息中的同号字段互不影响。
        val fieldKey = prefix + field.fieldNumber
        val count = fieldCountMap.getOrDefault(fieldKey, 0)
        fieldCountMap[fieldKey] = count + 1

        val occurrenceSuffix = if (count == 0) "" else "($count)"
        val fieldReference = "[$prefix${field.fieldNumber}$occurrenceSuffix]"

        if (field.type == "pb" && field.nestedFields != null) {
            result.append(indent)
                .append(fieldReference)
                .append("(pb):\n")

            // 每个嵌套消息独立统计其直接子字段，重复序号不会跨父消息累积。
            val nestedFieldCountMap = mutableMapOf<String, Int>()
            val nestedPrefix = "$prefix${field.fieldNumber}$occurrenceSuffix."
            field.nestedFields.forEach { nestedField ->
                formatField(result, nestedField, nestedPrefix, nestedFieldCountMap)
            }
            return
        }

        result.append(indent)
            .append(fieldReference)
            .append('(')
            .append(field.type)
            .append("):")

        if (field.value != null) {
            val displayValue = if (field.type == "s") {
                // 单行转义控制字符，防止字段值破坏格式化结果的层级布局。
                field.value
                    .replace("\n", "\\n")
                    .replace("\t", "\\t")
                    .replace("\r", "\\r")
            } else {
                field.value
            }
            result.append(displayValue)
        }
        result.append('\n')
    }

    /**
     * 判断解码后的字符串是否只包含参考实现允许直接展示的字符。
     *
     * @param value 使用 UTF-8 解码后的字段文本
     * @return 不含非法控制字符时返回 true
     */
    private fun isPrintableString(value: String): Boolean {
        if (value.isEmpty()) {
            return true
        }

        value.forEach { character ->
            // 参考逻辑实际只排除 TAB、LF、CR 之外的 C0 控制字符，其余 Unicode 字符均允许展示。
            if (character.code < 32 && character != '\t' && character != '\n' && character != '\r') {
                return false
            }
        }
        return true
    }
}
