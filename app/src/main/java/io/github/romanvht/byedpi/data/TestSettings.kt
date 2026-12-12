package io.github.romanvht.byedpi.data

data class TestSettings(
    val sites: List<String>,
    val commands: List<String>,
    val host: String,
    val port: Int,
    val delaySec: Int,
    val requestsCount: Int,
    val requestTimeout: Long,
    val requestLimit: Int,
    /** Sites of the screening stage of the quick test, empty when the quick test is off */
    val sample: List<String> = emptyList(),
    val finalists: Int = 0,
)
