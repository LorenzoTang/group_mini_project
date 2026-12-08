package club.data

/**
 * 极简 CSV 读写工具。
 *
 * 规则：
 *  - 字段里出现逗号、双引号、换行时，用双引号包起来；
 *  - 字段内部的换行写成 "\n"（两个字符），避免一条记录跨行；
 *  - 字段内部的双引号写成两个双引号，这是 CSV 的标准转义。
 */
object Csv {

    fun encodeField(value: String): String {
        val escaped = value
            .replace("\\", "\\\\")
            .replace("\r\n", "\n")
            .replace("\n", "\\n")
        return if (escaped.contains(',') || escaped.contains('"') || escaped.contains('\n')) {
            "\"" + escaped.replace("\"", "\"\"") + "\""
        } else {
            escaped
        }
    }

    fun encodeLine(fields: List<String>): String = fields.joinToString(",") { encodeField(it) }

    /** 解析一行 CSV，返回字段列表。 */
    fun parseLine(line: String): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                inQuotes && c == '"' && i + 1 < line.length && line[i + 1] == '"' -> {
                    current.append('"'); i++
                }
                c == '"' -> inQuotes = !inQuotes
                c == ',' && !inQuotes -> {
                    result.add(decodeField(current.toString())); current.clear()
                }
                else -> current.append(c)
            }
            i++
        }
        result.add(decodeField(current.toString()))
        return result
    }

    private fun decodeField(raw: String): String =
        raw.replace("\\n", "\n").replace("\\\\", "\\")
}
