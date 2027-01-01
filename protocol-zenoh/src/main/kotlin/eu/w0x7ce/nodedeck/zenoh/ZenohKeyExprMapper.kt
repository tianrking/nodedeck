package eu.w0x7ce.nodedeck.zenoh

import eu.w0x7ce.nodedeck.core.model.TopicCatalog
import kotlinx.serialization.Serializable

/**
 * Key-expression namespace conventions supported by NodeDeck's Zenoh adapter.
 */
@Serializable
enum class ZenohNamespaceProfile {
    /** NodeDeck standard namespace: `nodedeck/<robotId>/<topic_without_leading_slash>`. */
    NODEDECK_STANDARD,

    /** Matches `zenoh-bridge-ros2dds` default topic namespace: `rt/<topic_without_leading_slash>`. */
    ROS2_ZENOH_BRIDGE,
}

/**
 * Maps canonical NodeDeck topics (e.g. `/imu/data_raw`) to validated Zenoh key expressions
 * and reverse-maps inbound Zenoh key expressions back to NodeDeck topics.
 */
class ZenohKeyExprMapper(
    val profile: ZenohNamespaceProfile = ZenohNamespaceProfile.NODEDECK_STANDARD,
    val robotId: String = "rover01",
) {
    init {
        require(isValidSegment(robotId, allowWildcards = false)) {
            "Invalid Zenoh robotId segment: '$robotId'"
        }
    }

    val prefix: String = when (profile) {
        ZenohNamespaceProfile.NODEDECK_STANDARD -> "nodedeck/$robotId"
        ZenohNamespaceProfile.ROS2_ZENOH_BRIDGE -> "rt"
    }

    /**
     * Converts a NodeDeck topic (with or without leading `/`) into a validated Zenoh key expression.
     */
    fun toKeyExpr(topic: String): String {
        val trimmed = topic.trim()
        require(trimmed.isNotEmpty()) { "Topic must not be blank" }
        val withoutLeadingSlash = if (trimmed.startsWith('/')) trimmed.substring(1) else trimmed
        require(withoutLeadingSlash.isNotEmpty()) { "Topic '$topic' must contain at least one segment" }
        require(!withoutLeadingSlash.startsWith('/')) { "Topic '$topic' must not start with multiple slashes" }
        val keyExpr = "$prefix/$withoutLeadingSlash"
        return validateKeyExpr(keyExpr, allowWildcards = false)
    }

    /**
     * Reverse-maps a Zenoh key expression back to a canonical NodeDeck topic (with leading `/`).
     * Returns `null` if the key expression is invalid or does not belong to this mapper's namespace prefix.
     */
    fun toTopic(keyExpr: String): String? {
        if (!isValidKeyExpr(keyExpr, allowWildcards = false)) return null
        val expectedPrefix = "$prefix/"
        if (!keyExpr.startsWith(expectedPrefix)) return null
        val remainder = keyExpr.removePrefix(expectedPrefix)
        if (remainder.isEmpty()) return null
        return "/$remainder"
    }

    fun cmdVelKeyExpr(): String = toKeyExpr(TopicCatalog.CMD_VEL)

    companion object {
        private val FORBIDDEN_CHARS = setOf('?', '#', '$')

        /**
         * Validates a Zenoh key expression against canonical Zenoh rules:
         * - Non-empty, no leading `/`, no trailing `/`, no empty segments (`//`)
         * - No whitespace, control chars, or selector-reserved chars (`?`, `#`, `$`)
         * - No `.` or `..` path traversal segments
         * - Wildcards (`*`, `**`) only permitted when [allowWildcards] is true
         */
        fun isValidKeyExpr(keyExpr: String, allowWildcards: Boolean = false): Boolean {
            if (keyExpr.isEmpty()) return false
            if (keyExpr.startsWith('/') || keyExpr.endsWith('/')) return false
            val segments = keyExpr.split('/')
            var prevDoubleStar = false
            for (segment in segments) {
                if (!isValidSegment(segment, allowWildcards = allowWildcards)) return false
                val isDoubleStar = segment == "**"
                if (isDoubleStar && prevDoubleStar) return false
                prevDoubleStar = isDoubleStar
            }
            return true
        }

        fun validateKeyExpr(keyExpr: String, allowWildcards: Boolean = false): String {
            require(isValidKeyExpr(keyExpr, allowWildcards = allowWildcards)) {
                "Invalid Zenoh key expression: '$keyExpr'"
            }
            return keyExpr
        }

        fun isValidSegment(segment: String, allowWildcards: Boolean = false): Boolean {
            if (segment.isEmpty()) return false
            if (segment == "." || segment == "..") return false
            if (!allowWildcards && segment.contains('*')) return false
            if (allowWildcards && segment.contains("***")) return false
            for (ch in segment) {
                if (ch == '/' || ch.isWhitespace() || ch.isISOControl() || ch in FORBIDDEN_CHARS) {
                    return false
                }
            }
            return true
        }
    }
}
