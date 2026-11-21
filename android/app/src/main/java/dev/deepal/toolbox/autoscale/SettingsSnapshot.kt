package dev.deepal.toolbox.autoscale

/** One revision must identify one complete settings snapshot. */
internal class SettingsSnapshot private constructor(source: Source) {
    interface Source {
        fun string(key: String, fallback: String?): String?
        fun integer(key: String, fallback: Int): Int
        fun bool(key: String, fallback: Boolean): Boolean
    }

    val packageName: String = source.string("packageName", "") ?: ""
    val appLabel: String = source.string("appLabel", "") ?: ""
    val scalePercent: Int = source.integer("scalePercent", 100)
    val enabled: Boolean = source.bool("enabled", false)
    val revision: String = source.string("revision", "initial") ?: "initial"
    val rulesJson: String? = source.string("rulesJson", null)

    companion object {
        fun read(lock: Any, source: Source): SettingsSnapshot = synchronized(lock) { SettingsSnapshot(source) }
    }
}
