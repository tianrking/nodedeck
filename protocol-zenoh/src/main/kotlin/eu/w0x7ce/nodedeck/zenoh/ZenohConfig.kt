package eu.w0x7ce.nodedeck.zenoh

import eu.w0x7ce.nodedeck.core.model.TopicCatalog
import kotlinx.serialization.Serializable

/**
 * Transport mode used by [ZenohProtocolAdapter].
 */
@Serializable
enum class ZenohTransportMode {
    /** Talks directly to `zenohd` + `zenoh-plugin-rest` via HTTP PUT and SSE subscription. */
    REST_BRIDGE,

    /** Low-latency framed TCP pub/sub to a local Zenoh bridge. */
    LAN_TCP_BRIDGE,

    /** Best-effort ultra-low-latency UDP datagrams for high-rate telemetry (IMU/odom). */
    LAN_UDP_BRIDGE,
}

/**
 * Configuration for [ZenohProtocolAdapter].
 */
@Serializable
data class ZenohConfig(
    val mode: ZenohTransportMode = ZenohTransportMode.REST_BRIDGE,
    val endpointHost: String = "127.0.0.1",
    val endpointPort: Int = defaultPortFor(mode),
    val robotId: String = "rover01",
    val namespaceProfile: ZenohNamespaceProfile = ZenohNamespaceProfile.NODEDECK_STANDARD,
    val perTopicMinIntervalMs: Map<String, Long> = defaultRateLimitsFor(mode),
    val defaultMinIntervalMs: Long = 0L,
    val subscribeCmdVel: Boolean = true,
    val additionalSubscribeTopics: List<String> = emptyList(),
    val useHttps: Boolean = false,
    val connectTimeoutMs: Long = 3_000L,
    val readTimeoutMs: Long = 5_000L,
    val reconnectDelayMs: Long = 1_000L,
) {
    init {
        require(endpointHost.isNotBlank()) { "endpointHost must not be blank" }
        require(endpointPort in 1..65_535) { "endpointPort must be in 1..65535, got $endpointPort" }
        require(defaultMinIntervalMs >= 0L) { "defaultMinIntervalMs must be >= 0" }
        require(perTopicMinIntervalMs.values.all { it >= 0L }) {
            "All perTopicMinIntervalMs values must be >= 0"
        }
        require(connectTimeoutMs > 0L) { "connectTimeoutMs must be > 0" }
        require(readTimeoutMs > 0L) { "readTimeoutMs must be > 0" }
        require(reconnectDelayMs > 0L) { "reconnectDelayMs must be > 0" }
    }

    val restBaseUrl: String
        get() = "${if (useHttps) "https" else "http"}://$endpointHost:$endpointPort"

    fun minIntervalMsFor(topic: String): Long =
        perTopicMinIntervalMs[topic] ?: defaultMinIntervalMs

    companion object {
        const val DEFAULT_REST_PORT: Int = 8000
        const val DEFAULT_TCP_BRIDGE_PORT: Int = 7447
        const val DEFAULT_UDP_BRIDGE_PORT: Int = 7448

        fun defaultPortFor(mode: ZenohTransportMode): Int = when (mode) {
            ZenohTransportMode.REST_BRIDGE -> DEFAULT_REST_PORT
            ZenohTransportMode.LAN_TCP_BRIDGE -> DEFAULT_TCP_BRIDGE_PORT
            ZenohTransportMode.LAN_UDP_BRIDGE -> DEFAULT_UDP_BRIDGE_PORT
        }

        /**
         * Conservative default per-topic coalescing intervals for HTTP REST so 200 Hz IMU
         * or 30 Hz camera streams do not saturate HTTP connections.
         */
        fun defaultRateLimitsFor(mode: ZenohTransportMode): Map<String, Long> = when (mode) {
            ZenohTransportMode.REST_BRIDGE -> mapOf(
                TopicCatalog.IMU_RAW to 50L,
                TopicCatalog.IMU_FUSED to 50L,
                TopicCatalog.IMU_MAG to 100L,
                TopicCatalog.ARCORE_ODOM to 50L,
                TopicCatalog.ARCORE_POSE to 50L,
                TopicCatalog.CAMERA_RGB_COMPRESSED to 100L,
                TopicCatalog.CAMERA_DEPTH_RAW to 200L,
                TopicCatalog.ARCORE_POINT_CLOUD to 200L,
            )

            ZenohTransportMode.LAN_TCP_BRIDGE,
            ZenohTransportMode.LAN_UDP_BRIDGE,
            -> emptyMap()
        }
    }
}
