package dev.deepal.toolbox.apk

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** Android 二进制清单（AXML）格式错误。 */
class BinaryManifestException(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

/** 与 C# 版 `ManifestInfo` 一致的只读摘要；DPI/分屏字段留到阶段 2 再加入。 */
data class ManifestInfo(
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val activityCount: Int,
    val providerAuthorities: List<String> = emptyList(),
    val launcherActivityCount: Int = 0
)

/**
 * 读写 Android 二进制 XML 清单：chunk 模型 + 字符串池 + 属性。
 * 纯 Kotlin，无 Android 依赖，可在宿主 JVM 上直接单测。
 */
object BinaryManifest {
    private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    private const val MISSING = 0xFFFF_FFFFL
    private const val MAX_MANIFEST = 32 * 1024 * 1024
    private val packageName = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")

    fun read(bytes: ByteArray): ManifestInfo = describe(Document.parse(bytes))

    /**
     * 只改写根节点 `package` 属性指向的字符串，其他属性和节点保持原样。
     * 改完再解析一遍校验包名已生效、Activity 数不变、其余属性未被破坏。
     */
    fun setPackageName(bytes: ByteArray, name: String): ByteArray {
        if (!packageName.matches(name) || name.length > 255) throw BinaryManifestException("目标包名格式不正确：$name")
        val document = Document.parse(bytes)
        val before = describe(document)
        if (before.packageName == name) return bytes.copyOf()
        val root = document.root
        val attribute = root.attribute("package")
            ?: throw BinaryManifestException("清单缺少应用包名。")
        if (attribute.type != 0x03) throw BinaryManifestException("清单包名不是字符串属性，无法安全修改。")
        val beforeAttributes = attributes(document)
        val index = document.string(name)
        root.setPackageAttribute(attribute, index)
        val result = document.serialize()
        val after = describe(Document.parse(result))
        if (after != before.copy(packageName = name)) {
            throw BinaryManifestException("修改后的清单验证失败，已停止制作。")
        }
        assertOnlyPackageChanged(beforeAttributes, attributes(Document.parse(result)))
        return result
    }

    private fun assertOnlyPackageChanged(old: List<String>, new: List<String>) {
        if (old.size != new.size) throw BinaryManifestException("修改后的清单验证失败，已停止制作。")
        val changed = old.indices.filter { old[it] != new[it] }
        if (changed.size != 1 || !new[changed[0]].startsWith("manifest|null|package|3|")) {
            throw BinaryManifestException("修改后的清单验证失败，已停止制作。")
        }
    }

    private fun attributes(document: Document): List<String> = document.nodes.flatMap { node ->
        node.attributes.map { "${node.name}|${it.namespace}|${it.name}|${it.type}|${it.data}|${it.raw}" }
    }

    private fun describe(document: Document): ManifestInfo {
        val root = document.root
        val packageName = root.attribute("package")?.text
        if (packageName.isNullOrBlank()) throw bad("清单缺少应用包名。")
        val applications = root.children.filter { it.name == "application" }
        if (applications.size != 1) throw bad("清单必须包含且仅包含一个 application 节点。")
        val application = applications[0]
        val activities = application.children.filter { it.name == "activity" }
        val launcherActivities = activities.count { activity ->
            activity.children.any { child ->
                child.name == "intent-filter" && child.children.any { category ->
                    category.name == "category" &&
                        category.attribute("name", ANDROID_NS)?.text == "android.intent.category.LAUNCHER"
                }
            }
        }
        val providerAuthorities = application.children
            .filter { it.name == "provider" }
            .mapNotNull { it.attribute("authorities", ANDROID_NS)?.text }
            .flatMap { it.split(';') }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val low = root.attribute("versionCode", ANDROID_NS)
        val high = root.attribute("versionCodeMajor", ANDROID_NS)
        val versionCode = (low?.data ?: 0L) or ((high?.data ?: 0L) shl 32)
        return ManifestInfo(
            packageName = packageName,
            versionName = root.attribute("versionName", ANDROID_NS)?.text ?: "未知",
            versionCode = versionCode,
            activityCount = activities.size,
            providerAuthorities = providerAuthorities,
            launcherActivityCount = launcherActivities
        )
    }

    private class Attr(
        val name: String,
        val namespace: String?,
        val text: String,
        val type: Int,
        val data: Long,
        val raw: Long,
        val offset: Int
    )

    private class Node(
        val document: Document,
        var chunk: ByteArray,
        val name: String,
        val parent: Node?
    ) {
        val children = ArrayList<Node>()
        val attributes = ArrayList<Attr>()

        fun attribute(name: String, namespace: String? = null): Attr? =
            attributes.firstOrNull { it.name == name && it.namespace == namespace }

        fun readAttributes() {
            attributes.clear()
            val header = u16(chunk, 2)
            val start = header + u16(chunk, header + 8)
            val count = u16(chunk, header + 12)
            for (index in 0 until count) {
                val at = start + index * 20
                if (u16(chunk, at + 12) != 8 || chunk[at + 14].toInt() != 0) {
                    throw bad("清单属性值格式不受支持。")
                }
                val namespace = u32(chunk, at)
                val raw = u32(chunk, at + 8)
                val type = chunk[at + 15].toInt() and 0xFF
                val data = u32(chunk, at + 16)
                val rawText = if (raw != MISSING) document.getString(raw) else null
                // Android 对 TYPE_STRING 取 typed data 指向的字符串，不看 XML 里可选的 raw 拼写。
                val text = when (type) {
                    0x03 -> document.getString(data)
                    else -> rawText ?: if (type == 0x12) (if (data == 0L) "false" else "true") else data.toString()
                }
                val attribute = Attr(
                    name = document.getString(u32(chunk, at + 4)),
                    namespace = if (namespace == MISSING) null else document.getString(namespace),
                    text = text,
                    type = type,
                    data = data,
                    raw = raw,
                    offset = at
                )
                if (attributes.any { it.name == attribute.name && it.namespace == attribute.namespace }) {
                    throw bad("清单包含重复属性，无法安全处理。")
                }
                attributes.add(attribute)
            }
        }

        /** 把字符串属性的 raw 值与 typed data 都指向字符串池里的 index。 */
        fun setPackageAttribute(attribute: Attr, index: Long) {
            if (attribute.raw != MISSING) w32(chunk, attribute.offset + 8, index)
            w32(chunk, attribute.offset + 16, index)
            readAttributes()
        }
    }

    private class Document {
        val chunks = ArrayList<ByteArray>()
        val strings = ArrayList<String>()
        val nodes = ArrayList<Node>()
        private var header = ByteArray(0)
        private var pool = ByteArray(0)
        private var originalStringCount = 0
        private var resourceIdCount = 0
        private var hasMap = false

        val root: Node
            get() = nodes.firstOrNull { it.name == "manifest" && it.parent == null }
                ?: throw bad("文件不是有效的 Android 安装包清单。")

        fun getString(index: Long): String =
            if (index < strings.size) strings[index.toInt()] else throw bad("清单字符串引用超出范围。")

        fun string(text: String): Long {
            val existing = strings.indexOf(text)
            if (existing >= 0) return existing.toLong()
            strings.add(text)
            return (strings.size - 1).toLong()
        }

        fun serialize(): ByteArray {
            if (strings.size != originalStringCount) replaceChunk(pool, buildPool())
            val length = header.size + chunks.sumOf { it.size }
            val result = ByteArray(length)
            header.copyInto(result, 0)
            w32(result, 4, length.toLong())
            var offset = header.size
            for (chunk in chunks) {
                chunk.copyInto(result, offset)
                offset += chunk.size
            }
            return result
        }

        private fun replaceChunk(before: ByteArray, after: ByteArray) {
            val index = chunks.indexOfFirst { it === before }
            if (index < 0) throw bad("Android 清单字符串池位置异常。")
            chunks[index] = after
            if (pool === before) pool = after
        }

        private fun readPool() {
            val header = u16(pool, 2)
            if (header < 28) throw bad("清单字符串池格式不受支持。")
            val count = u32(pool, 8).toInt()
            val styles = u32(pool, 12).toInt()
            val start = u32(pool, 20).toInt()
            val styleStart = u32(pool, 24).toInt()
            if (count > 1_000_000 || styles > count || start < header + (count + styles) * 4L ||
                start > pool.size || styleStart != 0 && (styleStart < start || styleStart > pool.size)
            ) throw bad("清单字符串池长度异常。")
            requireRange(pool, header, (count + styles) * 4)
            val utf8 = (u32(pool, 16) and 0x100L) != 0L
            val limit = if (styleStart == 0) pool.size else styleStart
            for (index in 0 until count) {
                val cursor = Cursor(start + u32(pool, header + index * 4).toInt())
                var length = readLength(pool, cursor, utf8)
                if (utf8) length = readLength(pool, cursor, true)
                val byteLength = length * (if (utf8) 1 else 2)
                if (cursor.at < start || byteLength < 0 || cursor.at > limit - byteLength - (if (utf8) 1 else 2)) {
                    throw bad("清单字符串数据不完整。")
                }
                strings.add(decode(pool, cursor.at, byteLength, utf8))
            }
            originalStringCount = count
        }

        private fun buildPool(): ByteArray {
            val header = u16(pool, 2)
            val styles = u32(pool, 12).toInt()
            val oldStart = u32(pool, 20).toInt()
            val oldStyles = u32(pool, 24).toInt()
            val oldEnd = if (oldStyles == 0) pool.size else oldStyles
            val utf8 = (u32(pool, 16) and 0x100L) != 0L
            val data = ByteArrayOutputStream()
            data.write(pool, oldStart, oldEnd - oldStart)
            val offsets = ArrayList<Long>()
            for (index in 0 until originalStringCount) offsets.add(u32(pool, header + index * 4))
            for (index in originalStringCount until strings.size) {
                offsets.add(data.size().toLong())
                val text = strings[index]
                if (utf8) {
                    val encoded = text.toByteArray(Charsets.UTF_8)
                    writeLength(data, text.length, true)
                    writeLength(data, encoded.size, true)
                    data.write(encoded)
                    data.write(0)
                } else {
                    writeLength(data, text.length, false)
                    data.write(text.toByteArray(Charsets.UTF_16LE))
                    data.write(0)
                    data.write(0)
                }
            }
            while (data.size() % 4 != 0) data.write(0)
            val newStart = header + (strings.size + styles) * 4
            val newStyles = if (oldStyles == 0) 0 else newStart + data.size()
            val styleBytes = if (oldStyles == 0) ByteArray(0) else pool.copyOfRange(oldStyles, pool.size)
            val result = ByteArray(newStart + data.size() + styleBytes.size)
            pool.copyInto(result, 0, 0, header)
            w32(result, 4, result.size.toLong())
            w32(result, 8, strings.size.toLong())
            // 追加字符串后原表不再有序，必须清掉 sorted 标记。
            w32(result, 16, u32(pool, 16) and 0x1L.inv())
            w32(result, 20, newStart.toLong())
            w32(result, 24, newStyles.toLong())
            for (index in offsets.indices) w32(result, header + index * 4, offsets[index])
            pool.copyInto(result, header + strings.size * 4, header + originalStringCount * 4, header + originalStringCount * 4 + styles * 4)
            data.toByteArray().copyInto(result, newStart)
            if (newStyles != 0) styleBytes.copyInto(result, newStyles)
            return result
        }

        companion object {
            fun parse(bytes: ByteArray): Document = try {
                parseChecked(bytes)
            } catch (error: BinaryManifestException) {
                throw error
            } catch (error: IndexOutOfBoundsException) {
                throw bad("Android 清单数据损坏或格式不受支持。", error)
            } catch (error: ArithmeticException) {
                throw bad("Android 清单数据损坏或格式不受支持。", error)
            } catch (error: CharacterCodingException) {
                throw bad("Android 清单数据损坏或格式不受支持。", error)
            }

            private fun parseChecked(bytes: ByteArray): Document {
                if (bytes.size < 8 || bytes.size > MAX_MANIFEST || u16(bytes, 0) != 3) {
                    throw bad("仅支持标准 Android 二进制清单；不支持文本 XML、AAB 或损坏文件。")
                }
                val headerSize = u16(bytes, 2)
                if (headerSize < 8 || headerSize > bytes.size || u32(bytes, 4) != bytes.size.toLong()) {
                    throw bad("Android 清单文件长度不正确。")
                }
                val document = Document().apply { header = bytes.copyOfRange(0, headerSize) }
                val stack = ArrayList<Node>()
                var offset = headerSize
                while (offset < bytes.size) {
                    requireRange(bytes, offset, 8)
                    val type = u16(bytes, offset)
                    val header = u16(bytes, offset + 2)
                    val size = u32(bytes, offset + 4).toInt()
                    if (size < 8 || header < 8 || header > size) throw bad("Android 清单包含无效数据块。")
                    requireRange(bytes, offset, size)
                    val chunk = bytes.copyOfRange(offset, offset + size)
                    document.chunks.add(chunk)
                    when (type) {
                        0x0001 -> {
                            if (document.pool.isNotEmpty() || document.nodes.isNotEmpty()) {
                                throw bad("清单包含重复或位置异常的字符串池。")
                            }
                            document.pool = chunk
                            document.readPool()
                        }
                        0x0180 -> {
                            if (document.hasMap || header != 8 || (size - header) % 4 != 0 || document.nodes.isNotEmpty()) {
                                throw bad("清单资源映射格式不受支持。")
                            }
                            document.hasMap = true
                            document.resourceIdCount = (size - header) / 4
                        }
                        0x0100 -> {
                            if (header < 16 || size < header + 8) throw bad("清单命名空间格式损坏。")
                            document.getString(u32(chunk, header + 4))
                        }
                        0x0102 -> {
                            if (header < 16 || size < header + 20 || document.pool.isEmpty()) {
                                throw bad("清单节点格式损坏。")
                            }
                            val attributeStart = header + u16(chunk, header + 8)
                            val attributeSize = u16(chunk, header + 10)
                            val attributeCount = u16(chunk, header + 12)
                            if (attributeSize != 20 || attributeStart < header + 20) {
                                throw bad("清单属性编码格式不受支持。")
                            }
                            requireRange(chunk, attributeStart, attributeCount * attributeSize)
                            val node = Node(
                                document = document,
                                chunk = chunk,
                                name = document.getString(u32(chunk, header + 4)),
                                parent = stack.lastOrNull()
                            )
                            node.parent?.children?.add(node)
                            node.readAttributes()
                            document.nodes.add(node)
                            stack.add(node)
                        }
                        0x0103 -> {
                            if (header < 16 || size < header + 8 || stack.isEmpty() ||
                                stack.removeAt(stack.size - 1).name != document.getString(u32(chunk, header + 4))
                            ) throw bad("清单节点没有正确闭合。")
                        }
                    }
                    offset += size
                }
                if (stack.isNotEmpty() || document.pool.isEmpty() || document.nodes.isEmpty() ||
                    document.resourceIdCount > document.strings.size
                ) throw bad("Android 清单结构不完整。")
                if (document.nodes.count { it.parent == null } != 1) throw bad("Android 清单根节点数量异常。")
                return document
            }
        }
    }

    private class Cursor(var at: Int)

    private fun readLength(data: ByteArray, cursor: Cursor, utf8: Boolean): Int {
        if (utf8) {
            requireRange(data, cursor.at, 1)
            val first = data[cursor.at++].toInt() and 0xFF
            if (first and 0x80 == 0) return first
            requireRange(data, cursor.at, 1)
            return ((first and 0x7F) shl 8) or (data[cursor.at++].toInt() and 0xFF)
        }
        requireRange(data, cursor.at, 2)
        val value = u16(data, cursor.at)
        cursor.at += 2
        if (value and 0x8000 == 0) return value
        requireRange(data, cursor.at, 2)
        val next = u16(data, cursor.at)
        cursor.at += 2
        return ((value and 0x7FFF) shl 16) or next
    }

    private fun writeLength(output: ByteArrayOutputStream, length: Int, utf8: Boolean) {
        if (utf8) {
            if (length > 0x7FFF) throw bad("清单字符串过长，无法安全修改。")
            if (length > 0x7F) output.write((length shr 8) or 0x80)
            output.write(length)
        } else {
            if (length > 0x7FFF) {
                output.write(length shr 16)
                output.write((length shr 24) or 0x80)
            }
            output.write(length)
            output.write(length shr 8)
        }
    }

    private fun decode(data: ByteArray, offset: Int, length: Int, utf8: Boolean): String = try {
        val charset = if (utf8) Charsets.UTF_8 else Charsets.UTF_16LE
        charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(data, offset, length))
            .toString()
    } catch (error: CharacterCodingException) {
        throw bad("清单字符串不是有效的编码。", error)
    }

    private fun requireRange(bytes: ByteArray, offset: Int, length: Int) {
        if (offset < 0 || length < 0 || offset > bytes.size - length) throw bad("Android 清单数据不完整。")
    }

    private fun u16(bytes: ByteArray, at: Int): Int {
        if (at < 0 || at + 2 > bytes.size) throw bad("Android 清单数据不完整。")
        return (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8)
    }

    private fun u32(bytes: ByteArray, at: Int): Long {
        if (at < 0 || at + 4 > bytes.size) throw bad("Android 清单数据不完整。")
        return (bytes[at].toLong() and 0xFF) or
            ((bytes[at + 1].toLong() and 0xFF) shl 8) or
            ((bytes[at + 2].toLong() and 0xFF) shl 16) or
            ((bytes[at + 3].toLong() and 0xFF) shl 24)
    }

    private fun w16(bytes: ByteArray, at: Int, value: Int) {
        if (at < 0 || at + 2 > bytes.size) throw bad("Android 清单数据不完整。")
        bytes[at] = value.toByte()
        bytes[at + 1] = (value shr 8).toByte()
    }

    private fun w32(bytes: ByteArray, at: Int, value: Long) {
        if (at < 0 || at + 4 > bytes.size) throw bad("Android 清单数据不完整。")
        bytes[at] = value.toByte()
        bytes[at + 1] = (value shr 8).toByte()
        bytes[at + 2] = (value shr 16).toByte()
        bytes[at + 3] = (value shr 24).toByte()
    }

    private fun bad(message: String, cause: Throwable? = null) = BinaryManifestException(message, cause)
}
