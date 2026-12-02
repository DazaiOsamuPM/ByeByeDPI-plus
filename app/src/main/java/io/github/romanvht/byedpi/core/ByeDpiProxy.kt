package io.github.romanvht.byedpi.core

class ByeDpiProxy {
    companion object {
        init {
            System.loadLibrary("byedpi")
        }
    }

    fun startProxy(args: Array<String>): Int = jniStartProxy(args)

    fun stopProxy(): Int {
        return jniStopProxy()
    }

    /** Called only in the native process, before startProxy. */
    fun configureQuicStats(groups: List<String>): Boolean = jniConfigureQuicStats(groups.toTypedArray()) == 0

    /** [total blocked, total TCP fallback, per-service blocked..., per-service TCP fallback...]. */
    fun getQuicStats(serviceCount: Int): LongArray = jniGetQuicStats(serviceCount)

    private external fun jniStartProxy(args: Array<String>): Int
    private external fun jniStopProxy(): Int
    private external fun jniConfigureQuicStats(groups: Array<String>): Int
    private external fun jniGetQuicStats(serviceCount: Int): LongArray
}
