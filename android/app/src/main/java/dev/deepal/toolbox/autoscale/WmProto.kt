package dev.deepal.toolbox.autoscale

import java.io.IOException

/** Reads Android 14 WM proto, selecting requested overrides, never merged config. */
class WmProto {
    class Task {
        var id = 0
        var user = 0
        var display = 0
        var hash = 0
        var density = 0
        var widthPx = 0
        var heightPx = 0
        var widthDp = 0
        var heightDp = 0
        var smallestDp = 0
        var identity: String = ""
        var raw: IntArray = IntArray(0)
    }

    internal class Field {
        var wire = 0
        var number = 0L
        var bytes: ByteArray? = null
    }

    internal class Node {
        val fields = HashMap<Int, MutableList<Field>>()

        fun has(id: Int): Boolean = fields.containsKey(id)

        fun one(id: Int, wire: Int, required: Boolean): Field? {
            val list = fields[id]
            if (list == null) {
                if (required) throw IOException("Missing proto field $id")
                return null
            }
            if (list.size != 1 || list[0].wire != wire) {
                throw IOException("Ambiguous proto field $id")
            }
            return list[0]
        }

        fun number(id: Int, fallback: Int): Int {
            val field = one(id, 0, false) ?: return fallback
            return field.number.toInt()
        }

        fun text(id: Int): String {
            val field = one(id, 2, false) ?: return ""
            return String(field.bytes ?: ByteArray(0), Charsets.UTF_8)
        }

        fun node(id: Int, required: Boolean): Node {
            val field = one(id, 2, required) ?: return Node()
            return parse(field.bytes ?: ByteArray(0))
        }

        fun messages(id: Int): List<ByteArray> {
            val result = ArrayList<ByteArray>()
            val list = fields[id]
            if (list != null) {
                for (field in list) {
                    if (field.wire != 2) throw IOException("Wrong message wire")
                    result.add(field.bytes ?: ByteArray(0))
                }
            }
            return result
        }

        companion object {
            fun parse(bytes: ByteArray): Node {
                val node = Node()
                val position = intArrayOf(0)
                while (position[0] < bytes.size) {
                    val tag = readVarint(bytes, position)
                    val id = (tag ushr 3).toInt()
                    val wire = (tag and 7L).toInt()
                    if (id <= 0) throw IOException("Invalid proto tag")
                    val field = Field()
                    field.wire = wire
                    when (wire) {
                        0 -> field.number = readVarint(bytes, position)
                        2 -> {
                            val length = readVarint(bytes, position)
                            if (length < 0L || length > bytes.size - position[0]) {
                                throw IOException("Truncated proto")
                            }
                            val end = position[0] + length.toInt()
                            field.bytes = bytes.copyOfRange(position[0], end)
                            position[0] = end
                        }
                        1, 5 -> {
                            val length = if (wire == 1) 8 else 4
                            if (length > bytes.size - position[0]) throw IOException("Truncated scalar")
                            position[0] += length
                        }
                        else -> throw IOException("Unsupported proto wire type")
                    }
                    node.fields.getOrPut(id) { ArrayList() }.add(field)
                }
                return node
            }

            private fun readVarint(bytes: ByteArray, position: IntArray): Long {
                var value = 0L
                var shift = 0
                while (shift < 64) {
                    if (position[0] >= bytes.size) throw IOException("Truncated varint")
                    val byte = bytes[position[0]++].toInt() and 255
                    value = value or ((byte and 127).toLong() shl shift)
                    if (byte < 128) return value
                    shift += 7
                }
                throw IOException("Varint overflow")
            }
        }
    }

    companion object {
        @Throws(IOException::class)
        fun read(bytes: ByteArray): Map<Int, Task> {
            if (bytes.isEmpty() || bytes.size > 16 * 1024 * 1024) {
                throw IOException("Invalid WM dump size")
            }
            val root = Node.parse(bytes)
            val rwc = root.node(2, true)
            val result = HashMap<Int, Task>()
            walk(rwc.node(1, true), result, 0)
            return result
        }

        @Throws(IOException::class)
        internal fun walk(wc: Node, out: MutableMap<Int, Task>, depth: Int) {
            if (depth > 48) throw IOException("WM tree too deep")
            for (bytes in wc.messages(5)) {
                val child = Node.parse(bytes)
                var variants = 0
                for (field in 2..9) if (child.has(field)) variants++
                if (variants != 1) throw IOException("Unknown/ambiguous WM child")
                if (child.has(2)) {
                    walk(child.node(2, true), out, depth + 1)
                } else if (child.has(3)) {
                    walk(child.node(3, true).node(21, true).node(1, true), out, depth + 1)
                } else if (child.has(4)) {
                    walk(child.node(4, true).node(1, true), out, depth + 1)
                } else if (child.has(5)) {
                    val taskNode = child.node(5, true)
                    val tf = taskNode.node(31, true)
                    val twc = tf.node(1, true)
                    val cc = twc.node(1, true)
                    val raw = cc.node(1, true)
                    val full = cc.node(2, true)
                    val ident = twc.node(6, true)
                    val task = Task()
                    task.id = taskNode.number(2, 0)
                    task.hash = ident.number(1, 0)
                    task.user = ident.number(2, 0)
                    task.display = tf.number(2, 0)
                    task.identity = taskNode.text(13)
                    if (task.id <= 0 || task.hash == 0 || task.user < 0 || task.display < 0) {
                        throw IOException("Missing task identity")
                    }
                    task.raw = values(raw)
                    task.density = full.number(18, 0)
                    task.widthDp = full.number(15, 0)
                    task.heightDp = full.number(16, 0)
                    task.smallestDp = full.number(17, 0)
                    val window = full.node(19, false)
                    val rect = window.node(1, false)
                    task.widthPx = rect.number(3, 0) - rect.number(1, 0)
                    task.heightPx = rect.number(4, 0) - rect.number(2, 0)
                    if (task.widthPx <= 0 || task.heightPx <= 0) {
                        task.widthPx = Math.round(task.widthDp * task.density / 160f)
                        task.heightPx = Math.round(task.heightDp * task.density / 160f)
                    }
                    if (out.put(task.id, task) != null) throw IOException("Duplicate task id")
                    walk(twc, out, depth + 1)
                } else if (child.has(9)) {
                    walk(child.node(9, true).node(1, true), out, depth + 1)
                }
                // Activity/window/token children contain no task containers in the AOSP tree.
            }
        }

        @Throws(IOException::class)
        internal fun values(node: Node): IntArray {
            val values = intArrayOf(
                node.number(18, 0),
                node.number(15, 0),
                node.number(16, 0),
                node.number(17, 0)
            )
            for (value in values) {
                if (value < 0 || value > 65535) throw IOException("Invalid override value")
            }
            return values
        }
    }
}
