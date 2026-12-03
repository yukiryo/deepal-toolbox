package dev.deepal.toolbox.apk

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** Android 二进制清单（AXML）格式错误。 */
class BinaryManifestException(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

/** Android 二进制清单（AXML）只读摘要，含分屏兼容状态与 Split APK 判定。 */
data class ManifestInfo(
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val activityCount: Int,
    val providerAuthorities: List<String> = emptyList(),
    val launcherActivityCount: Int = 0,
    val isSplitApk: Boolean = false,
    val configuredActivityCount: Int = 0
)

/** 二进制清单改写结果：输出字节与可读变更摘要。 */
data class ManifestPatchResult(
    val bytes: ByteArray,
    val changes: List<String>
)

/**
 * 读写 Android 二进制 XML 清单：chunk 模型 + 字符串池 + 属性。
 * 纯 Kotlin，无 Android 依赖，可在宿主 JVM 上直接单测。
 */
object BinaryManifest {
    private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    private const val SPLIT_METADATA = "META_DATA_MULTI_WINDOW_MODE"
    private const val NAME_ID = 0x01010003L
    private const val VALUE_ID = 0x01010024L
    private const val RESIZABLE_ID = 0x010104f6L
    private const val MISSING = 0xFFFF_FFFFL
    private const val MAX_MANIFEST = 32 * 1024 * 1024
    private val packageName = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")

    fun read(bytes: ByteArray): ManifestInfo = describe(Document.parse(bytes))

    /**
     * 为深蓝 L06 车机导航分屏写入兼容声明：
     * 1. 为 `application` 与所有直属 `activity` 声明 `android:resizeableActivity="true"`；
     * 2. 为所有直属 `activity` 补充 `<meta-data android:name="META_DATA_MULTI_WINDOW_MODE" android:value="1" />`。
     */
    fun enableL06Split(bytes: ByteArray): ManifestPatchResult {
        val document = Document.parse(bytes)
        val info = describe(document)
        if (info.isSplitApk) {
            throw bad("这是拆分安装包（split APK），请使用包含完整程序的独立 APK。")
        }
        if (info.activityCount == 0) throw bad("安装包没有可配置的 Activity 页面。")
        val changes = ArrayList<String>()
        val app = document.nodes.singleOrNull { it.name == "application" && it.parent?.name == "manifest" }
            ?: throw bad("安装包清单缺少 application 节点。")
        val activities = document.nodes.filter { it.name == "activity" && it.parent === app }
        // activity-alias 继承目标 Activity 的配置，只改写实际 activity。
        val needsChanges = !isTrue(app.attribute("resizeableActivity", ANDROID_NS)) || activities.any { activity ->
            !isTrue(activity.attribute("resizeableActivity", ANDROID_NS)) || !metadataConfigured(activity)
        }
        if (!needsChanges) return ManifestPatchResult(bytes.copyOf(), emptyList())

        val android = document.findString(ANDROID_NS)
        if (android < 0 || !document.hasAndroidNamespace) {
            throw bad("清单缺少标准 Android 命名空间，无法安全修改。")
        }
        val androidIndex = android.toLong()
        val nameIndex = document.resourceString("name", NAME_ID)
        val valueIndex = document.resourceString("value", VALUE_ID)
        val resizeIndex = document.resourceString("resizeableActivity", RESIZABLE_ID)
        val metadataTag = document.string("meta-data")
        val metadataValue = document.string(SPLIT_METADATA)

        fun setResizable(node: Node, label: String) {
            if (isTrue(node.attribute("resizeableActivity", ANDROID_NS))) return
            node.setAttribute(androidIndex, resizeIndex, 0x12, MISSING)
            changes.add("$label：允许调整页面大小")
        }

        setResizable(app, "application")
        for (activity in activities) {
            val label = activity.attribute("name", ANDROID_NS)?.text ?: "（未命名 Activity）"
            setResizable(activity, label)
            val metadata = activity.children.filter {
                it.name == "meta-data" && it.attribute("name", ANDROID_NS)?.text == SPLIT_METADATA
            }
            if (metadata.size > 1) throw bad("页面 $label 存在重复分屏配置，无法安全修改。")
            if (metadata.size == 1) {
                if (metadataConfigured(activity)) continue
                if (metadata[0].attribute("resource", ANDROID_NS) != null) {
                    throw bad("页面 $label 的分屏配置使用资源引用，无法安全替换。")
                }
                metadata[0].setAttribute(androidIndex, valueIndex, 0x10, 1L)
                changes.add("$label：分屏兼容标记设为 1")
            } else {
                val addition = newMetadata(
                    ns = androidIndex,
                    tag = metadataTag,
                    name = nameIndex,
                    value = valueIndex,
                    key = metadataValue,
                    line = activity.lineNumber
                )
                document.insertAfter(activity, addition)
                changes.add("$label：添加分屏兼容标记")
            }
        }

        val result = document.serialize()
        val verified = describe(Document.parse(result))
        if (verified.packageName != info.packageName ||
            verified.activityCount != info.activityCount ||
            verified.configuredActivityCount != verified.activityCount
        ) {
            throw bad("修改后的清单验证失败，已停止制作。")
        }
        return ManifestPatchResult(result, changes.toList())
    }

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
        val configured = activities.count { activity ->
            metadataConfigured(activity) && (isTrue(activity.attribute("resizeableActivity", ANDROID_NS)) ||
                (activity.attribute("resizeableActivity", ANDROID_NS) == null &&
                    isTrue(application.attribute("resizeableActivity", ANDROID_NS))))
        }
        val isSplit = root.attribute("split") != null ||
            root.attribute("configForSplit", ANDROID_NS) != null ||
            isTrue(root.attribute("isSplitRequired", ANDROID_NS)) ||
            !root.attribute("requiredSplitTypes", ANDROID_NS)?.text.isNullOrBlank() ||
            root.attribute("isFeatureSplit", ANDROID_NS)?.let { isTrue(it) } == true ||
            root.children.any { it.name == "uses-split" } ||
            application.children.any {
                it.name == "meta-data" &&
                    it.attribute("name", ANDROID_NS)?.text == "com.android.vending.splits.required" &&
                    isTrue(it.attribute("value", ANDROID_NS))
            }
        return ManifestInfo(
            packageName = packageName,
            versionName = root.attribute("versionName", ANDROID_NS)?.text ?: "未知",
            versionCode = versionCode,
            activityCount = activities.size,
            providerAuthorities = providerAuthorities,
            launcherActivityCount = launcherActivities,
            isSplitApk = isSplit,
            configuredActivityCount = configured
        )
    }

    private fun isTrue(attribute: Attr?): Boolean = attribute != null &&
        ((attribute.type == 0x12 && attribute.data != 0L) || attribute.text == "true")

    private fun metadataConfigured(node: Node): Boolean {
        val entries = node.children.filter {
            it.name == "meta-data" && it.attribute("name", ANDROID_NS)?.text == SPLIT_METADATA
        }
        return entries.size == 1 && entries[0].attribute("value", ANDROID_NS)?.let {
            (it.type == 0x10 || it.type == 0x11) && it.data == 1L
        } == true
    }

    private fun newMetadata(ns: Long, tag: Long, name: Long, value: Long, key: Long, line: Long): List<ByteArray> {
        val start = ByteArray(76)
        w16(start, 0, 0x0102)
        w16(start, 2, 16)
        w32(start, 4, start.size.toLong())
        w32(start, 8, line)
        w32(start, 12, MISSING)
        w32(start, 16, MISSING)
        w32(start, 20, tag)
        w16(start, 24, 20)
        w16(start, 26, 20)
        w16(start, 28, 2)
        writeAttr(start, 36, ns, name, 0x03, key)
        writeAttr(start, 56, ns, value, 0x10, 1L)
        val end = ByteArray(24)
        w16(end, 0, 0x0103)
        w16(end, 2, 16)
        w32(end, 4, 24L)
        w32(end, 8, line)
        w32(end, 12, MISSING)
        w32(end, 16, MISSING)
        w32(end, 20, tag)
        return listOf(start, end)
    }

    private fun writeAttr(data: ByteArray, at: Int, ns: Long, name: Long, type: Int, value: Long) {
        w32(data, at, ns)
        w32(data, at + 4, name)
        w32(data, at + 8, MISSING)
        w16(data, at + 12, 8)
        data[at + 14] = 0
        data[at + 15] = type.toByte()
        w32(data, at + 16, value)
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
        val lineNumber: Long
            get() = u32(chunk, 8)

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

        fun setAttribute(ns: Long, name: Long, type: Int, value: Long) {
            val textName = document.getString(name)
            val existing = attribute(textName, if (ns == MISSING) null else document.getString(ns))
            if (existing != null) {
                writeAttr(chunk, existing.offset, ns, name, type, value)
                readAttributes()
                return
            }
            val header = u16(chunk, 2)
            val start = header + u16(chunk, header + 8)
            val count = u16(chunk, header + 12)
            var insertIndex = count
            val targetResourceId = document.resourceId(name)
            for (index in 0 until count) {
                val currentName = u32(chunk, start + index * 20 + 4)
                if (document.resourceId(currentName) > targetResourceId) {
                    insertIndex = index
                    break
                }
            }
            val at = start + insertIndex * 20
            val changed = ByteArray(chunk.size + 20)
            chunk.copyInto(changed, 0, 0, at)
            chunk.copyInto(changed, at + 20, at, chunk.size)
            writeAttr(changed, at, ns, name, type, value)
            w32(changed, 4, changed.size.toLong())
            w16(changed, header + 12, count + 1)
            for (field in intArrayOf(header + 14, header + 16, header + 18)) {
                val index = u16(changed, field)
                if (index > insertIndex) w16(changed, field, index + 1)
            }
            document.replaceChunk(chunk, changed)
            chunk = changed
            readAttributes()
        }
    }

    private class Document {
        val chunks = ArrayList<ByteArray>()
        val strings = ArrayList<String>()
        val resourceIds = ArrayList<Long>()
        val nodes = ArrayList<Node>()
        var hasAndroidNamespace = false
            private set
        private var header = ByteArray(0)
        private var pool = ByteArray(0)
        private var map: ByteArray? = null
        private var originalStringCount = 0
        private var resourceIdsDirty = false
        private var hasMap = false

        val root: Node
            get() = nodes.firstOrNull { it.name == "manifest" && it.parent == null }
                ?: throw bad("文件不是有效的 Android 安装包清单。")

        fun getString(index: Long): String =
            if (index < strings.size) strings[index.toInt()] else throw bad("清单字符串引用超出范围。")

        fun findString(text: String): Int = strings.indexOf(text)

        fun string(text: String): Long {
            val existing = findString(text)
            if (existing >= 0) return existing.toLong()
            strings.add(text)
            return (strings.size - 1).toLong()
        }

        fun resourceId(index: Long): Long =
            if (index in 0 until resourceIds.size) resourceIds[index.toInt()] else 0L

        fun resourceString(text: String, id: Long): Long {
            for (index in strings.indices) {
                if (strings[index] == text && resourceId(index.toLong()) == id) return index.toLong()
            }
            // 同名字符串可以合法存在，保留原有索引含义，只在末尾追加新项。
            val index = strings.size
            strings.add(text)
            while (resourceIds.size <= index) resourceIds.add(0L)
            resourceIds[index] = id
            resourceIdsDirty = true
            return index.toLong()
        }

        fun insertAfter(parent: Node, addition: List<ByteArray>) {
            val index = chunks.indexOfFirst { it === parent.chunk }
            if (index < 0) throw bad("Android 清单节点位置异常。")
            chunks.addAll(index + 1, addition)
        }

        fun serialize(): ByteArray {
            if (strings.size != originalStringCount) replaceChunk(pool, buildPool())
            if (resourceIdsDirty) {
                val mapChunk = ByteArray(8 + resourceIds.size * 4)
                w16(mapChunk, 0, 0x0180)
                w16(mapChunk, 2, 8)
                w32(mapChunk, 4, mapChunk.size.toLong())
                for (index in resourceIds.indices) w32(mapChunk, 8 + index * 4, resourceIds[index])
                val currentMap = map
                if (currentMap != null) {
                    replaceChunk(currentMap, mapChunk)
                } else {
                    val poolIndex = chunks.indexOfFirst { u16(it, 0) == 0x0001 }
                    chunks.add(poolIndex + 1, mapChunk)
                }
                map = mapChunk
            }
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

        fun replaceChunk(before: ByteArray, after: ByteArray) {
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
                            document.map = chunk
                            var at = header
                            while (at < size) {
                                document.resourceIds.add(u32(chunk, at))
                                at += 4
                            }
                        }
                        0x0100 -> {
                            if (header < 16 || size < header + 8) throw bad("清单命名空间格式损坏。")
                            if (document.getString(u32(chunk, header + 4)) == ANDROID_NS) {
                                document.hasAndroidNamespace = true
                            }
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
                    document.resourceIds.size > document.strings.size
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
