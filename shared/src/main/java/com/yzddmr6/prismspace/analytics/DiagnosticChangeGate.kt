package com.yzddmr6.prismspace.analytics

/** "Only when it changed": the last line per key, per process (the first one always passes). */
internal class ChangeGate {
    private val lastByKey = HashMap<String, String>()

    @Synchronized
    fun changed(key: String, line: String): Boolean {
        if (lastByKey[key] == line) return false
        lastByKey[key] = line
        return true
    }
}
