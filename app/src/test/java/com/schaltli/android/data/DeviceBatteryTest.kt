package com.schaltli.android.data

import com.schaltli.android.mqtt.BrokerConfig
import com.schaltli.android.mqtt.MqttRepository
import java.net.ServerSocket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The phone's battery as device topics (the designer's
 * docs/device-contract.md §2.18): the system's number, no value without a
 * battery, and a value only the device sets.
 */
class DeviceBatteryTest {

    private val topics = listOf(
        Topic(id = "b", topic = "device/battery", type = "numeric", local = true, device = true),
        Topic(id = "v", topic = "local/view", local = true, initial = "flow"),
    )

    @Test
    fun `the system's number and state`() {
        assertEquals(mapOf("device/battery" to "57", "device/charging" to "true"), DeviceBattery.of(true, 57, 100, 2).values)
        assertEquals(mapOf("device/battery" to "50", "device/charging" to "false"), DeviceBattery.of(true, 128, 255, 3).values)
        // Full on the cable (5) and not charging on it (4) are not charging.
        assertFalse(DeviceBattery.of(true, 100, 100, 5).charging)
        assertFalse(DeviceBattery.of(true, 80, 100, 4).charging)
    }

    @Test
    fun `without a battery, or with nothing to go by, no value`() {
        assertEquals(emptyMap<String, String>(), DeviceBattery.of(false, 100, 100, 2).values)
        assertEquals(emptyMap<String, String>(), DeviceBattery.of(true, -1, -1, -1).values)
    }

    @Test
    fun `only a declared device topic has the value, from the load on, and it can go away`() {
        val repository = MqttRepository()
        repository.setDeviceValues(mapOf("device/battery" to "57", "device/charging" to "true"))
        assertTrue(repository.topicValues.value.isEmpty())
        repository.setLocalTopics(LocalTopics(topics))
        assertEquals(mapOf("device/battery" to "57", "local/view" to "flow"), repository.topicValues.value)
        repository.setDeviceValues(mapOf("device/battery" to "56", "device/charging" to "false"))
        assertEquals("56", repository.topicValues.value["device/battery"])
        assertNull(repository.topicValues.value["device/charging"])
        repository.setDeviceValues(emptyMap())
        assertEquals(mapOf("local/view" to "flow"), repository.topicValues.value)
    }

    @Test
    fun `a write changes nothing, a new connection neither`() {
        val repository = MqttRepository()
        try {
            repository.setLocalTopics(LocalTopics(topics))
            repository.setDeviceValues(mapOf("device/battery" to "57"))
            assertTrue(repository.publish("device/battery", "12"))
            assertEquals("57", repository.topicValues.value["device/battery"])
            repository.connect(BrokerConfig(host = "127.0.0.1", port = ServerSocket(0).use { it.localPort }), emptySet())
            assertEquals("57", repository.topicValues.value["device/battery"])
        } finally {
            repository.disconnect()
        }
    }

    @Test
    fun `one of the name that is not declared as the device's is a topic like any other`() {
        val local = LocalTopics(listOf(Topic(id = "b", topic = "device/battery")))
        assertFalse(local.isLocal("device/battery"))
        assertFalse(local.isDevice("device/battery"))
        // `device` alone is enough to keep it off the broker.
        assertTrue(LocalTopics(listOf(Topic(id = "b", topic = "device/battery", device = true))).isLocal("device/battery"))
    }
}
