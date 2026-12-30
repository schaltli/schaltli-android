package com.schaltli.android.data

/**
 * A project's local topics (the designer's docs/device-contract.md §2.9,
 * docs/2026-10-13-local-topics.md): values this display keeps for itself.
 * Never subscribed, a write applied at once and never published, and each
 * starts at its `initial` whenever a project is loaded.
 *
 * Only a declared topic is local, whatever its name looks like, and a
 * reference to one is compared without its `#path`.
 *
 * A device topic (§2.18) is one of them whose value the device sets
 * ([DeviceBattery]): a write to it does nothing, and it has no initial value.
 */
class LocalTopics(topics: List<Topic>) {
    val names: Set<String> = topics.filter { it.local || it.device }.map { it.topic }.toSet()

    /** Every local topic that has an initial value, with it. */
    val initialValues: Map<String, String> =
        topics.filter { it.local && !it.device && it.initial != null }.associate { it.topic to it.initial!! }

    /** Those of them the device supplies itself. */
    val deviceNames: Set<String> = topics.filter { it.device }.map { it.topic }.toSet()

    fun isLocal(reference: String): Boolean =
        names.isNotEmpty() && splitTopicPath(reference).topic in names

    fun isDevice(reference: String): Boolean =
        deviceNames.isNotEmpty() && splitTopicPath(reference).topic in deviceNames

    companion object {
        val NONE = LocalTopics(emptyList())
    }
}
