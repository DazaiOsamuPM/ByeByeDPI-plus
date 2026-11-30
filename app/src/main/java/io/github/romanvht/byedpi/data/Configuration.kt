package io.github.romanvht.byedpi.data

data class QuicServiceConfig(
    val id: String = "",
    val name: String = "",
    val domains: List<String> = emptyList(),
)

data class Configuration(
    val args: List<String>,
    val host: String,
    val port: Int,
    val dns: String = "",
    val ipv6: Boolean = false,
    val appListType: String = "disable",
    val apps: List<String> = emptyList(),
    val quicStatsEnabled: Boolean = false,
    val quicStatsServices: List<QuicServiceConfig> = emptyList(),
)
