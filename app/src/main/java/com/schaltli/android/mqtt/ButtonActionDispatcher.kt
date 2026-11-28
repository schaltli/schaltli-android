package com.schaltli.android.mqtt

import com.schaltli.android.data.ScreenGraph
import com.schaltli.android.data.ScreenGraphProject
import com.schaltli.android.data.ButtonAction
import com.schaltli.android.data.ButtonValues
import com.schaltli.android.data.combinedValues
import com.schaltli.android.data.resolveTopicValue
import com.schaltli.android.data.splitTopicPath
import com.schaltli.android.data.Project
import com.schaltli.android.data.ScreenObject
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * Runs a [ButtonAction] the same way the firmware's own
 * `Application::dispatchButtonAction` (`Application.cpp:285`) does, minus
 * the hardware-button override-resolution step (screen-level
 * `buttonActions` overriding a device-wide `hardwareButtons[].defaultAction`)
 * - an android-platform device ships no physical buttons at all, so a
 * SoftwareButton's action comes straight from its own `properties.action`
 * (see [actionOf]), not from a buttonId lookup chain. Fires once per tap,
 * same as the firmware only firing on press.
 *
 * The one id-keyed lookup that does exist here is a swipe: `swipe-left`,
 * `swipe-right`, `swipe-up` and `swipe-down` are four firmware-invented
 * button ids the designer offers on every touch-capable device
 * (lib/device-description.ts), and a screen's own `buttonActions` map binds
 * them - so a swipe arrives as an ordinary [ButtonAction] and needs nothing
 * special once [com.schaltli.android.ui.swipeNavigation] has named it.
 */
class ButtonActionDispatcher(
    private val mqttRepository: MqttRepository,
    private val onNavigate: (screenId: String) -> Unit,
    // A "device-action" reaches whatever the platform itself provides rather
    // than anything in the project. This platform declares none since its
    // screen menu went with the screen graph (§2.10).
    private val onDeviceAction: (deviceActionId: String) -> Unit = {},
    // A popup over the current screen, and closing it (the designer's
    // docs/device-contract.md §2.5). Whether one is open is the app's own
    // state, kept by whoever shows it.
    private val onOpenPopup: (popupId: String) -> Unit = {},
    private val onClosePopup: () -> Unit = {},
    // The project's way into the device settings (the designer's
    // docs/2026-11-18-device-settings.md decision 6); the old id, which
    // opened setup, opens them too.
    private val onOpenDeviceSettings: () -> Unit = {},
) {
    fun dispatch(action: ButtonAction, project: Project, currentScreenId: String) {
        when (action.type) {
            "next-screen", "previous-screen", "goto-screen", "goto-neighbour" -> {
                val target = navigationTarget(action, project, currentScreenId) ?: return
                onNavigate(target)
            }
            "send-mqtt" -> {
                val topic = action.mqttTopic ?: return
                val text = action.mqttMessage ?: ""
                if (action.literal) {
                    mqttRepository.publish(topic, text)
                    return
                }
                // `{topic:…}` filled in, «Only when» not yes: nothing goes
                // out. «Then clear»: a local topic only (button-values).
                val values = mqttRepository.topicValues.value
                val message = ButtonValues.pressedMessage(
                    text,
                    action.onlyWhen,
                    { name -> combinedValues(project, values)[name] },
                    { path -> if (splitTopicPath(path).topic in values) resolveTopicValue(path, project, values) else null },
                ) ?: return
                mqttRepository.publish(topic, message)
                action.clears?.takeIf { mqttRepository.isLocalTopic(it) }?.let { mqttRepository.publish(it, "") }
            }
            "device-action" -> {
                val id = action.deviceActionId ?: return
                onDeviceAction(id)
            }
            "open-popup" -> {
                // Only a popup the project has: anything else does nothing,
                // as for a device that does not know the id.
                val popup = project.popups.find { it.id == action.targetScreenId } ?: return
                if (project.popupFence == null) return
                onOpenPopup(popup.id)
            }
            "close-popup" -> onClosePopup()
            OPEN_DEVICE_SETTINGS, LEGACY_SETUP_MODE -> onOpenDeviceSettings()
        }
    }

    companion object {
        const val OPEN_DEVICE_SETTINGS = "open-device-settings"
        const val LEGACY_SETUP_MODE = "goto-setup-mode"

        /** Whether some button or swipe of the project opens the device settings (decision 7). */
        fun opensDeviceSettings(project: Project): Boolean {
            fun opens(action: ButtonAction?) = action?.type == OPEN_DEVICE_SETTINGS || action?.type == LEGACY_SETUP_MODE
            fun walk(objects: List<com.schaltli.android.data.ScreenObject>): Boolean =
                objects.any { opens(it.actionOf()) || walk(it.children) }
            return (project.screens + project.popups).any { screen -> screen.buttonActions.values.any(::opens) || walk(screen.objects) }
        }

        /**
         * The screen this action would arrive at, or null if it is not a
         * navigation at all.
         *
         * Pulled out of [dispatch] so that the screen a swipe *slides
         * towards* and the screen it *lands on* cannot be worked out
         * differently. A follow-the-finger swipe has to draw the incoming
         * screen before it knows whether the gesture will be completed, and
         * a second copy of this arithmetic - the wrap-around in particular -
         * would eventually slide in one screen and land on another.
         */
        fun navigationTarget(action: ButtonAction, project: Project, currentScreenId: String): String? =
            when (action.type) {
                // Over the main row (§2.10), past hidden and docked screens;
                // from a screen off it, from its page.
                "next-screen", "previous-screen" ->
                    ScreenGraphProject.rowStep(project, currentScreenId, if (action.type == "next-screen") 1 else -1)
                "goto-screen" -> project.screens.find { it.id == action.targetScreenId }?.id
                // The screen lying on that side (§2.10); none there: nothing.
                "goto-neighbour" -> {
                    val side = ScreenGraph.edgeFrom(action.side)
                    val screen = project.screens.find { it.id == currentScreenId }
                    if (side == null || screen == null) null else ScreenGraphProject.neighbourId(project, screen, side)
                }
                else -> null
            }
    }
}

private val actionJson = Json { ignoreUnknownKeys = true }

/** Parses a SoftwareButton's `properties.action` (embedded JSON) into a [ButtonAction], or null if absent/malformed. */
fun ScreenObject.actionOf(): ButtonAction? {
    val actionElement = properties["action"] as? JsonObject ?: return null
    return try {
        actionJson.decodeFromJsonElement(ButtonAction.serializer(), actionElement)
    } catch (e: Exception) {
        null
    }
}
