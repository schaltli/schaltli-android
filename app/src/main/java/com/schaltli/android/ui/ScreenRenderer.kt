package com.schaltli.android.ui

import com.schaltli.android.data.ScreenGraph
import com.schaltli.android.data.ScreenGraphProject
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.schaltli.android.data.Project
import com.schaltli.android.data.Screen
import com.schaltli.android.data.ScreenObject
import com.schaltli.android.ui.objects.ClippedTo
import com.schaltli.android.ui.objects.clipShapesOf
import com.schaltli.android.data.ButtonAction
import com.schaltli.android.data.liveIconPath
import com.schaltli.android.data.resolveLiveText
import com.schaltli.android.data.resolvePlaceholders
import com.schaltli.android.data.resolveTopicValue
import com.schaltli.android.ddf.DeviceIdentity
import com.schaltli.android.ui.objects.EnergyDiagramView
import com.schaltli.android.ui.objects.ClockView
import com.schaltli.android.ui.objects.ArcLevelView
import com.schaltli.android.ui.objects.IconPathView
import com.schaltli.android.ui.objects.TextFieldView
import com.schaltli.android.ui.objects.TimeFieldView
import com.schaltli.android.ui.objects.BoxView
import com.schaltli.android.ui.objects.CameraView
import com.schaltli.android.ui.objects.LineView
import com.schaltli.android.ui.objects.LevelIndicatorView
import com.schaltli.android.ui.objects.MqttDataLineView
import com.schaltli.android.ui.objects.MqttIconFieldView
import com.schaltli.android.ui.objects.SoftwareButtonView
import com.schaltli.android.ui.objects.SwitchView
import com.schaltli.android.ui.objects.ToggleButtonView
import com.schaltli.android.ui.objects.TabControlView
import com.schaltli.android.ui.objects.TextBoxView
import com.schaltli.android.ui.objects.parseHexColor
import com.schaltli.android.ui.objects.stringOrNull
import java.io.File

/**
 * Renders one screen: the flattened background PNG (already has this
 * screen's static box/line/icon objects baked in - see
 * `lib/android-export.ts` in the designer repo) full-bleed, then the
 * screen's *dynamic* objects on top via [DynamicObjectView]. 1 project unit
 * = 1dp: the Android DDF's reference resolution (360x800) was deliberately
 * chosen to already be dp-scaled, so no separate fit/scale step is applied
 * here - a real device's own density handles the rest, same as any other
 * dp-based Compose layout.
 */
@Composable
fun ScreenRenderer(
    screen: Screen,
    project: Project,
    topicValues: Map<String, String>,
    // What a finger asked of a value, keyed by topic: a settable level draws
    // it as its marker until the installation answers (MqttRepository's
    // askedValues, the designer's docs/2026-09-17-settable-level.md).
    askedValues: Map<String, String> = emptyMap(),
    assetFileOf: (String) -> File,
    onAction: (ButtonAction) -> Unit,
    // A finger set a level: the value goes to its write topic, and the same
    // value is remembered for the marker topic so the marker shows it until
    // the installation answers (decision 6c).
    onSetLevel: (markerTopic: String, writeTopic: String, value: String, payload: String?, final: Boolean) -> Unit = { _, _, _, _, _ -> },
    // A finger chose a Switch state: it publishes through [onAction] like a
    // button, and this remembers what was asked so the ring stays up until
    // the installation answers on the read topic.
    onAsked: (readTopic: String, readValue: String) -> Unit = { _, _ -> },
    // A popup's ground - colour and picture - shows only inside its fence;
    // its objects are drawn where they are, inside or not (the designer's
    // docs/device-contract.md §2.5). Null for a screen, which fills it all.
    backgroundClip: Shape? = null,
    // How far the pull tabs stand nudged towards the middle (§2.10).
    pullTabNudge: Int = 0,
    modifier: Modifier = Modifier,
) {
    val backgroundColor = screen.backgroundColor?.let(::parseHexColor) ?: Color.White
    // The screen's guarded controls (docs/2026-11-15-guard.md): a new layer
    // for another screen or another bundle, so they start locked (E2).
    val guards = remember(screen.id, com.schaltli.android.ui.LocalBundleInstallation.current) { com.schaltli.android.ui.objects.GuardLayer() }

    Box(
        modifier = modifier
            .size(width = project.screenWidth.dp, height = project.screenHeight.dp)
            .then(if (backgroundClip == null) Modifier.background(backgroundColor) else Modifier)
            .onGloballyPositioned { guards.root = it.positionInRoot() },
    ) {
      androidx.compose.runtime.CompositionLocalProvider(com.schaltli.android.ui.objects.LocalGuards provides guards) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(if (backgroundClip != null) Modifier.clip(backgroundClip).background(backgroundColor) else Modifier),
        ) {
        // No background picture: the export bakes none since 2026-10-13
        // (tasks/android-draws-all-plan.md) - the screen is its colour, and
        // every object below draws itself.
        }

        for (obj in screen.objects.sortedByZIndex()) {
            // Clipped by the free area it came from, where it was (§2.1 `clip`).
            val clips = clipShapesOf(obj)
            val view: @Composable () -> Unit = {
                DynamicObjectView(
                    obj,
                    project,
                    topicValues,
                    assetFileOf,
                    onAction,
                    screen.backgroundColor,
                    askedValues,
                    onSetLevel,
                    onAsked,
                )
            }
            if (clips.isEmpty()) view() else ClippedTo(clips, view)
        }
        // The pull tabs (§2.10), over the objects and in the screen's picture,
        // so they slide with it: boxes with round ends, as every renderer
        // draws a box, on the edges of what moves beside the navigator.
        screen.pullTabColor?.let { color ->
            val sides = ScreenGraphProject.tabSides(project, screen)
            if (sides.isNotEmpty()) {
                val nav = navigatorOf(project, screen)?.first
                val area = ScreenGraph.contentArea(project.screenWidth, project.screenHeight, nav?.edge, nav?.thickness ?: 0)
                for (side in sides) {
                    val r = ScreenGraph.tabRect(side, area, pullTabNudge)
                    BoxView(
                        ScreenObject(
                            id = "pull-tab-${side.key}",
                            type = "box",
                            x = r.x.toDouble(),
                            y = r.y.toDouble(),
                            width = r.width.toDouble(),
                            height = r.height.toDouble(),
                            properties = JsonObject(
                                mapOf(
                                    "fillColor" to JsonPrimitive(color),
                                    "strokeColor" to JsonPrimitive(color),
                                    "strokeWidth" to JsonPrimitive(0),
                                    "cornerRadius" to JsonPrimitive(ScreenGraph.TAB_RADIUS),
                                ),
                            ),
                        ),
                    )
                }
            }
        }
      }
        // Every cover over everything it guards, and the hint (§2.14).
        com.schaltli.android.ui.objects.GuardLayerView(guards, com.schaltli.android.ui.objects.LocalPanelAsleep.current)
    }
}

/**
 * Draw order, ties broken by object id.
 *
 * `sortedBy { it.zIndex }` alone is a stable sort, so two objects sharing a
 * zIndex came out in whatever order the JSON happened to list them. The
 * designer breaks the same tie with `a.zIndex - b.zIndex ||
 * a.id.localeCompare(b.id)` (lib/object-order.ts), which is a total order -
 * the same two objects can never come out in a different sequence twice.
 *
 * The firmware learned this the expensive way on 2026-08-25: its std::sort
 * was given only `zIndex <`, and the first HIL run that ever had two
 * equal-zIndex objects overlapping - a label and a Switch - reported 1533
 * differing pixels, with each side drawing the other one on top. Both were
 * "correct" by their own rule; only one of them had a rule. Adding Switch
 * support here is exactly what makes that overlap reachable on this target
 * too, so the tie-break comes with it.
 *
 * Kotlin's String.compareTo is a byte-order comparison, close enough to
 * localeCompare for object ids, which this app only ever generates out of
 * ASCII.
 */
fun List<ScreenObject>.sortedByZIndex(): List<ScreenObject> =
    sortedWith(compareBy({ it.zIndex }, { it.id }))

/**
 * Type-based dispatch for one object - the Compose equivalent of the
 * firmware's `ScreenRenderer::renderObject` switch (`ScreenRenderer.cpp:133`)
 * and the designer's `drawObject`. Every type draws itself, box, line and
 * fixed icon included since 2026-10-13 (no baked background any more); a
 * bare "panel" outside a switcher has nothing of its own to draw.
 */
@Composable
fun DynamicObjectView(
    obj: ScreenObject,
    project: Project,
    topicValues: Map<String, String>,
    assetFileOf: (String) -> File,
    onAction: (ButtonAction) -> Unit,
    // What a level's colours are worked out against: an arc's anti-aliased
    // edges mix into it, and a bar's unfilled track is half of it (the
    // designer's docs/2026-09-19-slider-look.md, decision 12 - the control
    // has no background of its own any more). Passed down rather than looked
    // up because a nested object has no way back to the screen that owns it.
    screenBackgroundColor: String?,
    // What a finger asked of a value, and where a set value goes: a settable
    // level draws the request as its marker and publishes on a tap
    // (docs/2026-09-17-settable-level.md in the designer repo).
    askedValues: Map<String, String> = emptyMap(),
    onSetLevel: (markerTopic: String, writeTopic: String, value: String, payload: String?, final: Boolean) -> Unit = { _, _, _, _, _ -> },
    /** A Switch's own version of the above: it publishes through [onAction]. */
    onAsked: (readTopic: String, readValue: String) -> Unit = { _, _ -> },
) {
    // The marker's value for a level object: what a finger asked of it, else
    // what the installation says its setpoint is. Keyed by topic, because two
    // bars on one dimmer are one value and both show the request.
    fun markerValueFor(o: ScreenObject): String {
        val setpointTopic = o.properties.stringOrNull("setpointTopic")?.takeIf { it.isNotEmpty() }
        val markerTopic = setpointTopic ?: o.properties.stringOrNull("topic") ?: ""
        askedValues[markerTopic]?.let { return it }
        return setpointTopic?.let { resolveTopicValue(it, project, topicValues) } ?: ""
    }

    // The value a level shows: the report - except on the handbook's dimmer
    // (a settable level with no setpoint of its own) while a finger's request
    // is outstanding, where it is what the finger asked, fill and handle
    // together. The heater's pattern and a read-only gauge keep the report.
    // The firmware's ColorScreenRenderer::shownLevelValue and the designer's
    // say the same (2026-09-27).
    fun shownLevelValue(o: ScreenObject, reported: String): String {
        val setpointTopic = o.properties.stringOrNull("setpointTopic")?.takeIf { it.isNotEmpty() }
        val writeTopic = o.properties.stringOrNull("writeTopic")?.takeIf { it.isNotEmpty() }
        val topic = o.properties.stringOrNull("topic") ?: return reported
        if (setpointTopic == null && writeTopic != null) askedValues[topic]?.let { return it }
        return reported
    }

    when (obj.type) {
        "text" -> {
            // Recomposed whenever topicValues changes, so a text follows the
            // topics its placeholders name as a bound object follows its own.
            val context = LocalContext.current
            val identity = remember { DeviceIdentity.deviceName(context) to DeviceIdentity.deviceId(context) }
            // A project for 1.4 carries liveText beside `text` (the same text
            // lowered to placeholders, for the devices before) and is read
            // through its live values (the designer's docs/device-contract.md §2.6).
            val liveText = obj.properties.stringOrNull("liveText")
            val text = if (!liveText.isNullOrEmpty()) {
                resolveLiveText(liveText, obj.properties, project, topicValues, identity.first, identity.second)
            } else {
                resolvePlaceholders(
                    obj.properties.stringOrNull("text") ?: "", project, topicValues, identity.first, identity.second,
                )
            }
            TextBoxView(obj, project, text, assetFileOf)
        }
        "live-text" -> {
            val value = resolveTopicValue(obj.properties.stringOrNull("topic"), project, topicValues)
            TextBoxView(obj, project, value, assetFileOf)
        }
        "live-icon" -> {
            val value = resolveTopicValue(obj.properties.stringOrNull("topic"), project, topicValues)
            MqttIconFieldView(obj, value, assetFileOf)
        }
        // A slider is a bar a finger can move: the same view, and it draws a
        // handle because the type says so (docs/2026-09-20-control-split.md
        // in the designer repo).
        "bar", "slider" -> {
            val value = shownLevelValue(obj, resolveTopicValue(obj.properties.stringOrNull("topic"), project, topicValues))
            LevelIndicatorView(
                obj, project, value, markerValueFor(obj), screenBackgroundColor, assetFileOf, onSetLevel,
            )
        }
        "gauge", "dial" -> {
            val value = shownLevelValue(obj, resolveTopicValue(obj.properties.stringOrNull("topic"), project, topicValues))
            // Resolved here rather than inside the view for the same reason
            // every other topic is: one place knows how a topic reference
            // (including its "#jsonpath" suffix) turns into a value.
            // What a finger asked of it wins over the installation's older
            // target: it is that setpoint the finger is setting.
            val setpoint = markerValueFor(obj).takeIf { it.isNotEmpty() }
                ?: obj.properties.stringOrNull("setpointTopic")?.let { resolveTopicValue(it, project, topicValues) }
            ArcLevelView(obj, project, value, setpoint, screenBackgroundColor, assetFileOf, onSetLevel)
        }
        "switch", "button-group" -> {
            val topic = obj.properties.stringOrNull("topic")
            val value = resolveTopicValue(topic, project, topicValues)
            // What a finger asked of this switch and nothing has confirmed
            // yet - the ring, the same thing a level's marker is. Keyed by
            // the read topic, exactly as the designer keys its own.
            SwitchView(
                obj, project, value,
                askedValue = topic?.let { askedValues[it] } ?: "",
                screenBackgroundColor = screenBackgroundColor,
                assetFileOf = assetFileOf,
                onAction = onAction,
                onAsked = onAsked,
            )
        }
        "button" -> SoftwareButtonView(obj, project, assetFileOf, onAction, screenBackgroundColor)
        // A switch that is one tile (the designer's contract «toggle-button»).
        "toggle-button" -> {
            val topic = obj.properties.stringOrNull("topic")
            ToggleButtonView(
                obj, project, resolveTopicValue(topic, project, topicValues),
                askedValue = topic?.let { askedValues[it] } ?: "",
                screenBackgroundColor = screenBackgroundColor,
                assetFileOf = assetFileOf,
                onAction = onAction,
                onAsked = onAsked,
            )
        }
        // Read from its topic, or without one from its write topic (TimeFieldView).
        "time-field" -> {
            val topic = obj.properties.stringOrNull("topic")?.takeIf { it.isNotEmpty() }
                ?: obj.properties.stringOrNull("writeTopic")?.takeIf { it.isNotEmpty() }
            TimeFieldView(
                obj, project, resolveTopicValue(topic, project, topicValues),
                askedValue = topic?.let { askedValues[it] } ?: "",
                assetFileOf = assetFileOf,
                onAction = onAction,
                onAsked = onAsked,
            )
        }
        // Read from its topic, or without one from its write topic (TextFieldView).
        "text-field" -> {
            val topic = obj.properties.stringOrNull("topic")?.takeIf { it.isNotEmpty() }
                ?: obj.properties.stringOrNull("writeTopic")?.takeIf { it.isNotEmpty() }
            TextFieldView(
                obj, project, resolveTopicValue(topic, project, topicValues),
                askedValue = topic?.let { askedValues[it] } ?: "",
                assetFileOf = assetFileOf,
                onAction = onAction,
                onAsked = onAsked,
            )
        }
        "switcher" ->
            TabControlView(
                obj, project, topicValues, assetFileOf, onAction, screenBackgroundColor,
                askedValues, onSetLevel, onAsked,
            )
        "live-line" -> {
            val value = resolveTopicValue(obj.properties.stringOrNull("topic"), project, topicValues)
            MqttDataLineView(obj, value)
        }
        // A live icon is left out of the background (§2.6) and drawn here:
        // the icon its live value gives now; a fixed one its own.
        "icon" -> if (!obj.properties.stringOrNull("liveIconId").isNullOrEmpty()) {
            val context = LocalContext.current
            val identity = remember { DeviceIdentity.deviceName(context) to DeviceIdentity.deviceId(context) }
            IconPathView(obj, liveIconPath(obj.properties, project, topicValues, identity.first, identity.second), assetFileOf)
        } else {
            // A fixed icon, from the SVG the export gives it - drawn here
            // since 2026-10-13, as on every board, not baked into a background.
            IconPathView(obj, obj.path, assetFileOf)
        }
        // The energy diagram (the designer's docs/device-contract.md §2.8):
        // drawn from the core's places on every value of its topics.
        "energy-diagram" -> {
            val context = LocalContext.current
            val identity = remember { DeviceIdentity.deviceName(context) to DeviceIdentity.deviceId(context) }
            val ground = screenBackgroundColor?.let(::parseHexColor)?.takeIf { it != Color.Transparent } ?: Color.White
            EnergyDiagramView(obj, project, topicValues, ground, assetFileOf, identity.first, identity.second, onAction)
        }
        // Drawn here since 2026-10-13, as every board draws them (device
        // contract §2, «Static content»), not baked into a background.
        "box" -> BoxView(obj)
        "line" -> LineView(obj)
        // A camera's picture (the designer's docs/2026-11-09-camera.md).
        "camera" -> CameraView(obj)
        // A Clock (the designer's contract §2.17): the app's time from schaltli/clock.
        "clock" -> ClockView(obj, project, assetFileOf, screenBackgroundColor)
        else -> Unit // a panel outside a switcher draws nothing of its own.
    }
}
