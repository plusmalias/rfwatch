package com.rfwatch.app.repo

/**
 * Forgets entries not heard for [keepMs], except [keep]. Phones change Bluetooth address every few minutes, so a
 * map that keeps every address grows for as long as monitoring runs. Returns how many were dropped.
 */
internal fun <V> MutableMap<String, V>.dropUnheard(
    nowMs: Long, keepMs: Long, keep: Set<String> = emptySet(), lastHeardMs: (V) -> Long,
): Int {
    val before = size
    entries.removeAll { (id, v) -> id !in keep && cooledDown(nowMs, lastHeardMs(v), keepMs) }
    return before - size
}
