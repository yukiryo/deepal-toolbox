package dev.deepal.toolbox.landscape

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class LandscapeApp(
    val packageName: String,
    val label: String
)

data class LandscapeCompatRule(
    val changeId: String,
    val token: String,
    val name: String,
    val expectedEnabled: Boolean
)

/**
 * Android 14+ 按应用强制横屏系统兼容规则与参数白名单。
 *
 * 仅对指定包名下发 5 项经实车验证的 `am compat` 规则，不修改系统全局显示或方向设置。
 */
object LandscapeCompatRules {
    const val SELF_PACKAGE = "dev.deepal.toolbox"

    val RULES: List<LandscapeCompatRule> = listOf(
        LandscapeCompatRule("174042936", "FORCE_RESIZE_APP", "FORCE_RESIZE_APP", true),
        LandscapeCompatRule("265464455", "265464455", "OVERRIDE_ANY_ORIENTATION", true),
        LandscapeCompatRule("265451093", "265451093", "OVERRIDE_UNDEFINED_ORIENTATION_TO_NOSENSOR", true),
        LandscapeCompatRule("254631730", "254631730", "OVERRIDE_ENABLE_COMPAT_IGNORE_REQUESTED_ORIENTATION", true),
        LandscapeCompatRule("265452344", "265452344", "OVERRIDE_UNDEFINED_ORIENTATION_TO_PORTRAIT", false)
    )

    val RULE_BY_ID: Map<String, LandscapeCompatRule> = RULES.associateBy { it.changeId }

    val DUMP_COMMAND: List<String> = listOf("dumpsys", "platform_compat")

    fun isValidPackageName(packageName: String?, selfPackage: String = SELF_PACKAGE): Boolean {
        if (packageName.isNullOrEmpty()) return false
        if (packageName.length > 128 || packageName != packageName.trim()) return false
        if (packageName == selfPackage) return false
        val segments = packageName.split('.')
        if (segments.size < 2) return false
        return segments.all(::isValidPackageSegment)
    }

    private fun isValidPackageSegment(segment: String): Boolean {
        if (segment.isEmpty()) return false
        val first = segment[0]
        if (first !in 'A'..'Z' && first !in 'a'..'z') return false
        for (i in 1 until segment.length) {
            val ch = segment[i]
            val valid = ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '_'
            if (!valid) return false
        }
        return true
    }

    fun normalizeTargetPackages(packages: Iterable<String>?, selfPackage: String = SELF_PACKAGE): List<String> {
        if (packages == null) return emptyList()
        val result = ArrayList<String>()
        val seen = HashSet<String>()
        for (raw in packages) {
            val pkg = raw.trim()
            if (isValidPackageName(pkg, selfPackage) && seen.add(pkg)) {
                result.add(pkg)
            }
        }
        return result
    }

    fun normalizeApps(apps: Iterable<LandscapeApp>?, selfPackage: String = SELF_PACKAGE): List<LandscapeApp> {
        if (apps == null) return emptyList()
        val result = ArrayList<LandscapeApp>()
        val seen = HashSet<String>()
        for (app in apps) {
            val pkg = app.packageName.trim()
            if (!isValidPackageName(pkg, selfPackage) || !seen.add(pkg)) continue
            val label = app.label.trim().ifEmpty { pkg }
            result.add(LandscapeApp(pkg, label))
        }
        return result
    }

    fun enableCommands(packageName: String, selfPackage: String = SELF_PACKAGE): List<List<String>> {
        require(isValidPackageName(packageName, selfPackage)) { "非法应用包名" }
        return RULES.map { rule ->
            listOf("am", "compat", if (rule.expectedEnabled) "enable" else "disable", rule.token, packageName)
        }
    }

    fun resetCommands(packageName: String, selfPackage: String = SELF_PACKAGE): List<List<String>> {
        require(isValidPackageName(packageName, selfPackage)) { "非法应用包名" }
        return RULES.map { rule ->
            listOf("am", "compat", "reset", rule.token, packageName)
        }
    }

    fun pruneInstalledApps(
        apps: List<LandscapeApp>,
        isInstalled: (String) -> Boolean
    ): Pair<List<LandscapeApp>, List<LandscapeApp>> {
        val kept = ArrayList<LandscapeApp>(apps.size)
        val removed = ArrayList<LandscapeApp>()
        for (app in apps) {
            if (isInstalled(app.packageName)) kept.add(app) else removed.add(app)
        }
        return kept to removed
    }
}

/**
 * 纯字符扫描式 `dumpsys platform_compat` 回读解析器。
 *
 * 禁止使用含花括号的正则，避免 Android ART 的 ICU 正则引擎对 `{`/`}` 抛出 `PatternSyntaxException`。
 */
object LandscapeDumpParser {
    data class OverrideRecord(
        val changeId: String,
        val name: String,
        val enabled: Boolean
    )

    data class PackageReadback(
        val packageName: String,
        val records: Map<String, OverrideRecord>
    ) {
        val totalOverrideCount: Int
            get() = records.size

        val matchedExpectedCount: Int
            get() = LandscapeCompatRules.RULES.count { rule ->
                records[rule.changeId]?.enabled == rule.expectedEnabled
            }

        val isFullyApplied: Boolean
            get() = matchedExpectedCount == LandscapeCompatRules.RULES.size

        val isClean: Boolean
            get() = records.isEmpty()
    }

    /** 一次流式遍历同步提取多个目标包在 5 项兼容规则下的生效状态。 */
    class MultiPackageDumpFilter(targetPackages: Set<String>) {
        private val targets: Set<String> = LandscapeCompatRules.normalizeTargetPackages(targetPackages).toCollection(LinkedHashSet())
        private val found = LinkedHashMap<String, LinkedHashMap<String, OverrideRecord>>().apply {
            for (pkg in targets) put(pkg, LinkedHashMap())
        }

        fun accept(line: String?) {
            if (line.isNullOrEmpty() || targets.isEmpty()) return
            val changeId = extractChangeId(line) ?: return
            val rule = LandscapeCompatRules.RULE_BY_ID[changeId] ?: return

            val fromPkgMap = extractBracedBody(line, "packageOverrides")
                ?.let { parsePackageOverridesMap(it, targets) }
                ?: emptyMap()
            for ((pkg, enabled) in fromPkgMap) {
                found[pkg]?.put(changeId, OverrideRecord(changeId, rule.name, enabled))
            }

            if (fromPkgMap.size == targets.size) return
            val missing = if (fromPkgMap.isEmpty()) {
                targets
            } else {
                targets.filterTo(LinkedHashSet()) { it !in fromPkgMap }
            }
            if (missing.isEmpty()) return

            val fromRawMap = extractBracedBody(line, "rawOverrides")
                ?.let { parseRawOverridesMap(it, missing) }
                ?: emptyMap()
            for ((pkg, enabled) in fromRawMap) {
                found[pkg]?.put(changeId, OverrideRecord(changeId, rule.name, enabled))
            }
        }

        fun results(): Map<String, PackageReadback> {
            val out = LinkedHashMap<String, PackageReadback>(targets.size)
            for ((pkg, records) in found) {
                out[pkg] = PackageReadback(pkg, LinkedHashMap(records))
            }
            return out
        }
    }

    fun parseSingle(targetPackage: String, dump: String?): PackageReadback {
        val cleaned = targetPackage.trim()
        if (!LandscapeCompatRules.isValidPackageName(cleaned) || dump.isNullOrEmpty()) {
            return PackageReadback(cleaned, emptyMap())
        }
        return parseMulti(setOf(cleaned), dump)[cleaned] ?: PackageReadback(cleaned, emptyMap())
    }

    fun parseMulti(targetPackages: Set<String>, dump: String?): Map<String, PackageReadback> {
        val filter = MultiPackageDumpFilter(targetPackages)
        if (dump.isNullOrEmpty()) return filter.results()
        var start = 0
        val length = dump.length
        while (start < length) {
            val lf = dump.indexOf('\n', start)
            val end = if (lf >= 0) lf else length
            val lineEnd = if (end > start && dump[end - 1] == '\r') end - 1 else end
            filter.accept(dump.substring(start, lineEnd))
            start = end + 1
        }
        return filter.results()
    }

    internal fun extractChangeId(line: String): String? {
        val keyword = "changeid"
        var pos = 0
        val limit = line.length
        while (pos < limit) {
            val idx = indexOfWordIgnoreCase(line, keyword, pos)
            if (idx < 0) return null
            var cur = skipSpaces(line, idx + keyword.length)
            if (cur >= limit || line[cur] != '(') {
                pos = idx + keyword.length
                continue
            }
            cur = skipSpaces(line, cur + 1)
            val digitStart = cur
            while (cur < limit && line[cur] in '0'..'9') cur++
            if (cur > digitStart && (cur == limit || !isIdentifierChar(line[cur]))) {
                val candidate = line.substring(digitStart, cur)
                if (candidate in LandscapeCompatRules.RULE_BY_ID) return candidate
            }
            pos = idx + keyword.length
        }
        return null
    }

    internal fun extractBracedBody(line: String, fieldName: String): String? {
        var pos = 0
        val limit = line.length
        while (pos < limit) {
            val idx = indexOfWordIgnoreCase(line, fieldName, pos)
            if (idx < 0) return null
            var cur = skipSpaces(line, idx + fieldName.length)
            if (cur >= limit || line[cur] != '=') {
                pos = idx + fieldName.length
                continue
            }
            cur = skipSpaces(line, cur + 1)
            if (cur >= limit || line[cur] != '{') {
                pos = idx + fieldName.length
                continue
            }
            val bodyStart = cur + 1
            var depth = 1
            var scan = bodyStart
            while (scan < limit && depth > 0) {
                val ch = line[scan]
                if (ch == '{') depth++
                else if (ch == '}') depth--
                if (depth == 0) return line.substring(bodyStart, scan)
                scan++
            }
            // 未闭合的截断行返回 null，防止误读半截记录
            return null
        }
        return null
    }

    private fun parsePackageOverridesMap(body: String, targetPackages: Set<String>): Map<String, Boolean> {
        val result = LinkedHashMap<String, Boolean>()
        var start = 0
        val length = body.length
        while (start <= length) {
            val comma = body.indexOf(',', start)
            val end = if (comma >= 0) comma else length
            val eq = findCharInRange(body, '=', start, end)
            if (eq > start) {
                val key = trimmedSubstring(body, start, eq)
                if (key in targetPackages) {
                    val boolValue = parseBooleanValue(body, eq + 1, end)
                    if (boolValue != null) result[key] = boolValue
                }
            }
            if (comma < 0) break
            start = comma + 1
        }
        return result
    }

    private fun parseRawOverridesMap(body: String, targetPackages: Set<String>): Map<String, Boolean> {
        val result = LinkedHashMap<String, Boolean>()
        var start = 0
        var parenDepth = 0
        var braceDepth = 0
        val length = body.length
        for (i in 0..length) {
            val atEnd = i == length
            if (!atEnd) {
                when (body[i]) {
                    '(' -> parenDepth++
                    ')' -> if (parenDepth > 0) parenDepth--
                    '{' -> braceDepth++
                    '}' -> if (braceDepth > 0) braceDepth--
                }
            }
            if (atEnd || (body[i] == ',' && parenDepth == 0 && braceDepth == 0)) {
                val eq = findCharInRange(body, '=', start, i)
                if (eq > start) {
                    val key = trimmedSubstring(body, start, eq)
                    if (key in targetPackages) {
                        val enabled = extractEnabledFlag(body, eq + 1, i)
                        if (enabled != null) result[key] = enabled
                    }
                }
                start = i + 1
            }
        }
        return result
    }

    private fun extractEnabledFlag(text: String, from: Int, to: Int): Boolean? {
        val keyword = "enabled"
        var pos = from
        while (pos < to) {
            val idx = indexOfWordIgnoreCase(text, keyword, pos, to)
            if (idx < 0) return null
            var cur = skipSpaces(text, idx + keyword.length, to)
            if (cur < to && text[cur] == '=') {
                cur = skipSpaces(text, cur + 1, to)
                val wordStart = cur
                while (cur < to && text[cur].isLetter()) cur++
                if (cur > wordStart && (cur == to || !isIdentifierChar(text[cur]))) {
                    val token = text.substring(wordStart, cur).lowercase(Locale.ROOT)
                    if (token == "true") return true
                    if (token == "false") return false
                }
            }
            pos = idx + keyword.length
        }
        return null
    }

    private fun parseBooleanValue(text: String, from: Int, to: Int): Boolean? {
        val value = trimmedSubstring(text, from, to).lowercase(Locale.ROOT)
        return when (value) {
            "true" -> true
            "false" -> false
            else -> null
        }
    }

    private fun indexOfWordIgnoreCase(
        text: String,
        word: String,
        fromIndex: Int,
        limit: Int = text.length
    ): Int {
        val maxStart = limit - word.length
        var i = fromIndex.coerceAtLeast(0)
        while (i <= maxStart) {
            if (text.regionMatches(i, word, 0, word.length, ignoreCase = true)) {
                val leftOk = i == 0 || !isIdentifierChar(text[i - 1])
                val rightIdx = i + word.length
                val rightOk = rightIdx == limit || !isIdentifierChar(text[rightIdx])
                if (leftOk && rightOk) return i
            }
            i++
        }
        return -1
    }

    private fun findCharInRange(text: String, target: Char, from: Int, to: Int): Int {
        for (i in from until to) {
            if (text[i] == target) return i
        }
        return -1
    }

    private fun skipSpaces(text: String, from: Int, limit: Int = text.length): Int {
        var cur = from
        while (cur < limit && text[cur].isWhitespace()) cur++
        return cur
    }

    private fun trimmedSubstring(text: String, from: Int, to: Int): String {
        var left = from
        var right = to
        while (left < right && text[left].isWhitespace()) left++
        while (right > left && text[right - 1].isWhitespace()) right--
        return if (left < right) text.substring(left, right) else ""
    }

    private fun isIdentifierChar(ch: Char): Boolean =
        ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '_'
}

/** 台账模型、JSON 编解码与状态同步规划器。 */
object LandscapeSyncPolicy {
    enum class LedgerStatus {
        APPLIED,
        PARTIAL,
        PENDING_RESET
    }

    data class LandscapeLedgerEntry(
        val packageName: String,
        val label: String,
        val status: LedgerStatus,
        val updatedAtMs: Long
    )

    data class SyncPlan(
        val keptSelected: List<LandscapeApp>,
        val droppedUninstalledSelected: List<LandscapeApp>,
        val toApply: List<LandscapeApp>,
        val toReset: List<LandscapeLedgerEntry>
    )

    fun parseLedgerJson(raw: String?): List<LandscapeLedgerEntry> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            val result = ArrayList<LandscapeLedgerEntry>(array.length())
            val seen = HashSet<String>()
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val pkg = if (item.isNull("packageName")) "" else item.optString("packageName", "").trim()
                if (!LandscapeCompatRules.isValidPackageName(pkg) || !seen.add(pkg)) continue
                val rawLabel = if (item.isNull("appLabel")) "" else item.optString("appLabel", "")
                val label = rawLabel.trim().ifEmpty { pkg }
                val rawStatus = if (item.isNull("status")) "" else item.optString("status", "")
                val status = runCatching { LedgerStatus.valueOf(rawStatus.trim().uppercase(Locale.ROOT)) }
                    .getOrDefault(LedgerStatus.PENDING_RESET)
                val updatedAt = item.optLong("updatedAtMs", 0L).coerceAtLeast(0L)
                result.add(LandscapeLedgerEntry(pkg, label, status, updatedAt))
            }
            result
        }.getOrDefault(emptyList())
    }

    fun ledgerToJson(entries: Iterable<LandscapeLedgerEntry>): String {
        val array = JSONArray()
        val seen = HashSet<String>()
        for (entry in entries) {
            val pkg = entry.packageName.trim()
            if (!LandscapeCompatRules.isValidPackageName(pkg) || !seen.add(pkg)) continue
            array.put(
                JSONObject()
                    .put("packageName", pkg)
                    .put("appLabel", entry.label.trim().ifEmpty { pkg })
                    .put("status", entry.status.name)
                    .put("updatedAtMs", entry.updatedAtMs.coerceAtLeast(0L))
            )
        }
        return array.toString()
    }

    fun planSync(
        desiredEnabled: Boolean,
        selectedApps: List<LandscapeApp>,
        ledger: List<LandscapeLedgerEntry>,
        isInstalled: (String) -> Boolean,
        forceReapplyAll: Boolean = false
    ): SyncPlan {
        val normalizedSelected = LandscapeCompatRules.normalizeApps(selectedApps)
        val (kept, dropped) = LandscapeCompatRules.pruneInstalledApps(normalizedSelected, isInstalled)
        val normalizedLedger = dedupeLedger(ledger)

        if (!desiredEnabled || kept.isEmpty()) {
            return SyncPlan(
                keptSelected = kept,
                droppedUninstalledSelected = dropped,
                toApply = emptyList(),
                toReset = normalizedLedger
            )
        }

        val selectedSet = kept.mapTo(HashSet()) { it.packageName }
        val ledgerByPkg = normalizedLedger.associateBy { it.packageName }
        val toReset = normalizedLedger.filter { it.packageName !in selectedSet }
        val toApply = if (forceReapplyAll) {
            kept
        } else {
            kept.filter { app -> ledgerByPkg[app.packageName]?.status != LedgerStatus.APPLIED }
        }
        return SyncPlan(
            keptSelected = kept,
            droppedUninstalledSelected = dropped,
            toApply = toApply,
            toReset = toReset
        )
    }

    fun nextLedgerAfterApply(
        current: Map<String, LandscapeLedgerEntry>,
        app: LandscapeApp,
        succeededCount: Int,
        nowMs: Long
    ): Map<String, LandscapeLedgerEntry> {
        val next = LinkedHashMap(current)
        if (succeededCount <= 0) return next
        val status = if (succeededCount >= LandscapeCompatRules.RULES.size) {
            LedgerStatus.APPLIED
        } else {
            LedgerStatus.PARTIAL
        }
        next[app.packageName] = LandscapeLedgerEntry(
            packageName = app.packageName,
            label = app.label.ifBlank { app.packageName },
            status = status,
            updatedAtMs = nowMs.coerceAtLeast(0L)
        )
        return next
    }

    fun nextLedgerAfterReset(
        current: Map<String, LandscapeLedgerEntry>,
        entry: LandscapeLedgerEntry,
        succeededCount: Int,
        installed: Boolean,
        nowMs: Long
    ): Map<String, LandscapeLedgerEntry> {
        val next = LinkedHashMap(current)
        if (succeededCount >= LandscapeCompatRules.RULES.size || !installed) {
            next.remove(entry.packageName)
        } else {
            next[entry.packageName] = entry.copy(
                status = LedgerStatus.PENDING_RESET,
                updatedAtMs = nowMs.coerceAtLeast(0L)
            )
        }
        return next
    }

    private fun dedupeLedger(entries: List<LandscapeLedgerEntry>): List<LandscapeLedgerEntry> {
        val result = ArrayList<LandscapeLedgerEntry>(entries.size)
        val seen = HashSet<String>()
        for (entry in entries) {
            val pkg = entry.packageName.trim()
            if (!LandscapeCompatRules.isValidPackageName(pkg) || !seen.add(pkg)) continue
            result.add(entry.copy(packageName = pkg, label = entry.label.trim().ifEmpty { pkg }))
        }
        return result
    }
}
