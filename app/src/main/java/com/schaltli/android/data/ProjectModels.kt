package com.schaltli.android.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

// Mirrors the shape lib/android-export.ts actually writes into project.json
// in the designer repo (schaltli-designer) - field names and
// nesting were taken directly from a real exported bundle, not re-derived
// from the TypeScript types by hand, so they should stay in lockstep as
// long as this comment is kept true when either side changes.

@Serializable
data class Project(
    val platform: String = "android",
    val name: String,
    /**
     * The PIN the device settings ask for, 4 to 6 digits; null for none (the
     * designer's docs/2026-11-18-device-settings.md decision 8). Taken with
     * every install: a project without one takes the PIN away.
     */
    val settingsPin: String? = null,
    val screenWidth: Int,
    val screenHeight: Int,
    /**
     * How the device is meant to be mounted: 0, 90, 180 or 270 degrees from
     * its own native orientation, chosen in the designer and limited by what
     * the DDF's `allowedRotations` permits.
     *
     * [screenWidth]/[screenHeight] are already the post-rotation numbers, and
     * cannot stand in for this: a quarter turn swaps them, a half turn does
     * not, so 0 and 180 are the same pair. Absent in bundles exported before
     * 2026-09-21, which were all native.
     */
    val rotation: Int = 0,
    /**
     * What the panel can hold, as the designer's `settings.colorDepth` names
     * it: "24bit", "4bit" or "1bit".
     *
     * `lib/android-export.ts` writes no such field - it hard-codes 24 bit,
     * because a phone is a phone - so in practice this is always the default.
     * It is read rather than assumed all the same, because one rule depends on
     * it and has to be stated where it is read: anti-aliasing is for 24 bit
     * only. On a panel with two colours there is nothing to mix into, every
     * soft pixel snaps to black or white on the way to the glass, and the
     * firmware draws these shapes with whole pixels - so a soft edge here would
     * disagree with every other copy at once (the designer's
     * docs/2026-09-22-pill-raster.md, "Wo nicht geglättet wird").
     */
    val colorDepth: String = "24bit",
    /**
     * How a placeholder's F and N formats write a number (the designer's
     * docs/device-contract.md §2.4): one character each, the thousands one
     * may be empty. A bundle exported before 2026-10-05 has neither and gets
     * Switzerland's, the designer's default.
     */
    val decimalSeparator: String = ".",
    val thousandsSeparator: String = "'",
    /** The names a Clock writes dates with (the designer's contract §2.17); only with a clock. */
    val dateNames: DateNamesJson? = null,
    val fonts: List<FontEntry> = emptyList(),
    val topics: List<Topic> = emptyList(),
    val screens: List<Screen> = emptyList(),
    /**
     * Screens opened over the current one by an "open-popup" action, apart
     * from [screens] so that nothing paging through those ever meets one (the
     * designer's docs/device-contract.md §2.5). Absent before 2026-10-06.
     */
    val popups: List<Screen> = emptyList(),
    /** Where every popup's window is; null when the project has no popups. */
    val popupFence: PopupFence? = null,
    val exportedAt: String? = null,
    val version: String? = null,
    /**
     * Yes/no values the app works out itself from other values (the
     * designer's docs/device-contract.md §2.6), written in evaluation order.
     * Read raw and parsed once into [combinedOrder]. Absent before 1.4.
     */
    val combinedTopics: JsonArray = JsonArray(emptyList()),
    /**
     * The navigators (the designer's docs/device-contract.md §2.7): a strip
     * along an edge with an entry per listed screen; a screen names the one
     * it shows ([Screen.navigatorId]). Absent before 1.5.
     */
    val navigators: List<Navigator> = emptyList(),
    /**
     * The main row's screen ids in order (§2.10): what next and previous
     * walk. Empty in an export from before it - then the screens that are
     * not hidden ([ScreenGraphProject]).
     */
    val mainRow: List<String> = emptyList(),
) {
    /** [combinedTopics] parsed, ordered again so a hand-edited file computes right; none where one is circular. */
    val combinedOrder: List<CombinedTopics.CombinedTopic> by lazy {
        CombinedTopics.evaluationOrder(CombinedTopics.parse(combinedTopics))
    }
}

@Serializable
data class FontEntry(
    val id: String,
    val displayName: String,
    val size: Int,
    // Present for real TTF fonts (assets/fonts/<family>.ttf inside the
    // bundle); absent for a BDF-format entry, which an android-platform
    // device shouldn't ship anyway - see lib/android-export.ts.
    val path: String? = null,
    // Text baseline position (obj.y + ascent, see TextBoxView) - matches
    // the designer's own getFontAscent()/render-text-box.ts baseline math
    // and the firmware's drawTextBox(), both already pixel-verified. Without
    // this, Compose's Text composable manages its own internal baseline
    // from font metrics it derives itself, which measurably drifted from
    // both (2026-07-27 HIL finding).
    val ascent: Int? = null,
    val descent: Int? = null,
    // Where a TTF's capitals reach above the baseline, as the browser
    // measured them when the font was added (the designer's
    // add-ttf-font-dialog.tsx). A level indicator's number is placed from
    // this and nothing else, so without it the text would sit a row or two off
    // what the designer draws - see fontMetricsOf in LevelShape.kt. Absent for
    // a DDF-declared font, which nothing ever measured; four fifths of the
    // size stands in, on both sides.
    val baselineOffset: Double? = null,
)

@Serializable
data class Topic(
    val id: String,
    val topic: String,
    val type: String = "text", // "numeric" | "text" | "json"
    val examples: List<String> = emptyList(),
    val subtopics: List<JsonSubtopic> = emptyList(),
    // A local topic (device contract §2.9): kept by this display, never on
    // the broker; [initial] is its value after every load. See LocalTopics.
    val local: Boolean = false,
    val initial: String? = null,
    // One this device supplies itself (§2.18): local too, and only read.
    val device: Boolean = false,
)

@Serializable
data class JsonSubtopic(
    val id: String,
    val path: String,
    val type: String = "text", // the type of the VALUE once extracted
    val label: String? = null,
)

@Serializable
data class Screen(
    val id: String,
    val name: String,
    val backgroundColor: String? = null,
    // Path (inside the bundle) of the flattened background PNG - already
    // has this screen's static box/line/icon objects baked in, see
    // ScreenRenderer (M4): only the *dynamic* entries in `objects` below
    // get drawn again on top of it.
    val backgroundImage: String? = null,
    val buttonActions: Map<String, ButtonAction> = emptyMap(),
    val objects: List<ScreenObject> = emptyList(),
    // A popup's frame colours (§2.5): the theme's outline for its edge, the
    // scrim's colour. Absent on a screen.
    val borderColor: String? = null,
    val scrimColor: String? = null,
    // The navigator this screen shows (§2.7); null: none.
    val navigatorId: String? = null,
    // Out of next/previous paging, still a goto target, never the start (§2.7).
    val hidden: Boolean = false,
    // The screen graph (§2.10): the id of the screen lying on each edge
    // ("up", "down", "left", "right"), the edge the way back lies at (null on
    // the main row), and the pull tab's colour - its dark variant through the
    // XDark swap (ThemeVariant).
    val neighbours: Map<String, String> = emptyMap(),
    val back: String? = null,
    val pullTabColor: String? = null,
)

/** A navigator as exported (§2.7): entries of ordinary objects, relative to the entry. */
@Serializable
data class Navigator(
    val id: String,
    val edge: String = "left",
    val thickness: Int = 0,
    val entryLength: Int = 0,
    val backgroundColor: String? = null,
    // The line towards the screen (§2.7, 2026-10-10); none without it.
    val borderColor: String? = null,
    // The light/dark switch (§2.7, 1.6); none without it.
    val themeSwitch: NavigatorThemeSwitch? = null,
    val entries: List<NavigatorEntry> = emptyList(),
    // The way back (§2.10): on a screen off the main row the one entry, by
    // the way its arrow points ("up", "down", "left", "right"), laid out as
    // long as the strip.
    val back: Map<String, List<ScreenObject>> = emptyMap(),
)

/** The navigator's light/dark switch: where on the strip ("near", "far"), how long its place is, its objects relative to it. */
@Serializable
data class NavigatorThemeSwitch(
    val at: String = "",
    val length: Int = 0,
    val objects: List<ScreenObject> = emptyList(),
)

@Serializable
data class NavigatorEntry(
    val screenId: String,
    val normal: List<ScreenObject> = emptyList(),
    val active: List<ScreenObject> = emptyList(),
)

/**
 * A popup's window (the designer's docs/device-contract.md §2.5): centred,
 * 80 % of the display's area, a circle on a round display given by its
 * bounding square. Project units.
 */
@Serializable
data class PopupFence(
    val shape: String = "rect",
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
) {
    val isCircle: Boolean get() = shape == "circle"

    /** The same test as the designer's insideFence (lib/popup.ts) and the boards' PopupFence::contains. */
    fun contains(px: Double, py: Double): Boolean {
        if (isCircle) {
            val r = width / 2.0
            val dx = px - x - r
            val dy = py - y - r
            return dx * dx + dy * dy <= r * r
        }
        return px >= x && px < x + width && py >= y && py < y + height
    }

    /**
     * The round close button on the fence's edge (contract §2.5): its centre
     * on the top right corner, on a circle where the diagonal to the top
     * right meets the rim. The same numbers as the designer's popupCloseBadge
     * (lib/popup.ts) and the boards' popupCloseBadgeFor.
     */
    fun closeBadge(radius: Int): PopupCloseBadge {
        val hitRadius = radius * 8 / 5
        if (isCircle) {
            val r = width / 2.0
            val off = r * 0.70710678
            return PopupCloseBadge(Math.round(x + r + off).toInt(), Math.round(y + r - off).toInt(), radius, hitRadius)
        }
        return PopupCloseBadge(x + width, y, radius, hitRadius)
    }
}

/** The close button the app draws on an open popup, in project units. */
data class PopupCloseBadge(val cx: Int, val cy: Int, val radius: Int, val hitRadius: Int) {
    fun contains(px: Double, py: Double): Boolean {
        val dx = px - cx
        val dy = py - cy
        return dx * dx + dy * dy <= hitRadius.toDouble() * hitRadius
    }
}

/**
 * The close button's radius in dp: 36 dp across, about 5.7 mm. The DDF says
 * it too (screen.popupCloseRadius), so the designer shows it where the app
 * draws it.
 */
const val POPUP_CLOSE_RADIUS = 18

@Serializable
data class ButtonAction(
    // "next-screen" | "previous-screen" | "goto-screen" | "send-mqtt" | "device-action"
    // | "open-popup" (targetScreenId: a popup's id) | "close-popup"
    // | "goto-neighbour" (side: "up" | "down" | "left" | "right", §2.10)
    val type: String,
    val targetScreenId: String? = null,
    val mqttTopic: String? = null,
    val mqttMessage: String? = null,
    // Only for type "device-action": which of the device's own capabilities to
    // invoke, matched against the DDF's `deviceActions` list. This platform
    // declares none since its screen menu went with the screen graph (§2.10).
    val deviceActionId: String? = null,
    // Only for type "goto-neighbour": the side the screen lies on.
    val side: String? = null,
    // For "send-mqtt", the DDF feature "button-values" ([ButtonValues]): a
    // combined topic that must be yes for the press to send, and a local
    // topic set empty after it did.
    val onlyWhen: String? = null,
    val clears: String? = null,
    // What a person typed or picked (a text field, a time field, a switch's
    // value): sent as it is, never read for `{topic:…}` - a typed
    // «{topic:…}» must not send another topic's value.
    @kotlinx.serialization.Transient val literal: Boolean = false,
)

// `properties` is intentionally a loose JsonObject, not a sealed hierarchy
// of per-type classes - the designer's own ScreenmanObject.properties is
// `Record<string, any>` for the same reason (wildly different shapes per
// object type, and the export doesn't validate/narrow it either). Per-type
// composables in M4 pull out exactly the keys they need.
@Serializable
data class ScreenObject(
    val id: String,
    val type: String,
    val x: Double,
    val y: Double,
    val width: Double,
    val height: Double,
    @SerialName("zIndex") val zIndex: Int = 0,
    val properties: JsonObject = JsonObject(emptyMap()),
    // Only tab-control/panel objects have children (panels, and each
    // panel's own contained objects respectively) - recursive, same as the
    // designer's ScreenmanObject.children.
    val children: List<ScreenObject> = emptyList(),
    // Only meaningful on "icon" objects and live-icon's valueIconPairs
    // entries - path to the icon's SVG inside the bundle.
    val path: String? = null,
    // A "button": what it is drawn from (the designer's device contract,
    // «button»; docs/2026-11-04-native-buttons.md there). Every judgement -
    // colours, radius, pressed morph, where icon and label go - is the
    // designer's lib/button-shape.ts; this only draws it. Until 2026-11-04 a
    // button was two baked pictures, `path` and `pressedPath`.
    val look: ButtonLook? = null,
    /** The icon's square as the designer drew it in the normal face. */
    val iconPath: String? = null,
    /** The same in the pressed face, where it differs. */
    val iconPathPressed: String? = null,
    // A "toggle-button" (the designer's contract «toggle-button»;
    // docs/2026-11-06-toggle-button.md and docs/2026-11-11-led-look.md there):
    // a look per state, one for «nothing reported», the LED colour. Dark arrives as `looksDark` and
    // friends, which darkVariantOf puts in their place.
    val looks: List<ToggleLook>? = null,
    val noneLook: ToggleLook? = null,
    val ring: String? = null,
    // A guarded control's geometry beside `properties.guard` (the designer's
    // contract §2.14, lib/guard.ts exportedGuard), in the object's own space.
    val guard: GuardGeom? = null,
    // A styled gauge or bar (the designer's contract §2.15, lib/instrument-
    // export.ts): its baked face, the needle, the sweep or travel, the spring.
    val instrument: InstrumentGeom? = null,
    // A Clock (the designer's contract §2.17, lib/clock-export.ts): its baked
    // face, the hands each with its clock source, the texts with a pattern.
    val clock: ClockGeom? = null,
)

@Serializable
data class ClockHandGeom(
    /** "hour", "minute" or "second". */
    val source: String = "hour",
    val needle: com.schaltli.android.render.NeedleRaster.Description = com.schaltli.android.render.NeedleRaster.Description(),
)

@Serializable
data class ClockTextGeom(
    val pattern: String = "",
    val none: String = "",
    val glyphs: String = "",
    val chars: String = "",
    val cells: List<List<Int>> = emptyList(),
    val pad: Int = 0,
    val height: Int = 0,
    val x: Int = 0,
    val y: Int = 0,
    val align: String = "right",
    val color: Int = 0,
    /** A flip card, drawn with its hinge line; `transition` "flip" makes a change flip (§2.17). */
    val card: ClockCardGeom? = null,
    val transition: String? = null,
) {
    fun readout() = com.schaltli.android.render.Readout.Description(glyphs, chars, cells, pad, height, x, y, align, color, 0)
}

@Serializable
data class ClockCardGeom(val x: Int = 0, val y: Int = 0, val w: Int = 0, val h: Int = 0, val top: Int = 0, val bottom: Int = 0, val line: Int = 0) {
    fun card() = com.schaltli.android.render.FlipRaster.Card(x, y, w, h, top, bottom, line)
}

@Serializable
data class ClockGeom(
    val style: String = "",
    val face: String = "",
    /** Whether the seconds count: a redraw every second, the hands moving with them. */
    val seconds: Boolean = false,
    val hands: List<ClockHandGeom> = emptyList(),
    val texts: List<ClockTextGeom> = emptyList(),
    /** Style Text: its lines in the object's own font, colour and alignment, as a Live Text. */
    val lines: List<ClockLineGeom> = emptyList(),
)

@Serializable
data class ClockLineGeom(val pattern: String = "", val none: String = "")

/** `dateNames` (§2.17): days Sunday first, and the three date patterns. */
@Serializable
data class DateNamesJson(
    val dayShort: List<String> = emptyList(),
    val dayShortUpper: List<String> = emptyList(),
    val dayLong: List<String> = emptyList(),
    val monthShort: List<String> = emptyList(),
    val monthShortUpper: List<String> = emptyList(),
    val monthLong: List<String> = emptyList(),
    val short: String = "",
    val medium: String = "",
    val long: String = "",
) {
    fun names() = ClockTime.Names(dayShort, dayShortUpper, dayLong, monthShort, monthShortUpper, monthLong, short, medium, long)
}

@Serializable
data class InstrumentSweep(val from: Double = 0.0, val to: Double = 0.0)

@Serializable
data class InstrumentTravel(val x: Int = 0, val y: Int = 0)

@Serializable
data class InstrumentSpring(val frequency: Double = 1.0, val damping: Double = 1.0)

@Serializable
data class InstrumentGeom(
    val style: String = "",
    val face: String = "",
    val needle: com.schaltli.android.render.NeedleRaster.Description = com.schaltli.android.render.NeedleRaster.Description(),
    val sweep: InstrumentSweep? = null,
    val travel: InstrumentTravel? = null,
    val spring: InstrumentSpring? = null,
    /** The value in digits (vfd, night): the strip of characters and where they go. */
    val readout: com.schaltli.android.render.Readout.Description? = null,
)

/** Where a guarded control's cover lies and how far it must travel (§2.14). */
@Serializable
data class GuardGeom(
    val cover: GuardRect = GuardRect(),
    val travel: Double = 20.0,
    /** A button's or toggle button's corner lock. */
    val lock: GuardLockBox? = null,
    /** A button group's badge. */
    val badge: GuardBadge? = null,
)

@Serializable
data class GuardRect(val x: Double = 0.0, val y: Double = 0.0, val width: Double = 0.0, val height: Double = 0.0, val radius: Double = 0.0)

@Serializable
data class GuardLockBox(val x: Double = 0.0, val y: Double = 0.0, val size: Double = 0.0)

@Serializable
data class GuardBadge(val cx: Double = 0.0, val cy: Double = 0.0, val r: Double = 0.0, val lock: GuardLockBox = GuardLockBox())

/**
 * The state's label as a line of text (LED Horizontal: at the end of the
 * name's line; LED Vertical: under the name), in its own ink.
 */
@Serializable
data class ToggleSecond(val textX: Int = 0, val baseline: Int = 0, val fontId: String? = null, val ink: String? = null)

/** Korry's window word, centred, with its ink per fill. */
@Serializable
data class ToggleWord(
    val text: String = "",
    val textX: Int = 0,
    val baseline: Int = 0,
    val fontId: String? = null,
    val ink: String = "#000000",
    val askedInk: String = "#000000",
)

/**
 * The light (the designer's docs/2026-11-11-led-look.md): Korry's window or
 * an LED strip. `fill` for the state; `asked` and `askedDim` in turn while a
 * request waits; a 1-px `outline` where the track cannot be seen.
 */
@Serializable
data class ToggleLight(
    val x: Int = 0,
    val y: Int = 0,
    val w: Int = 0,
    val h: Int = 0,
    val r: Int = 0,
    val fill: String = "#000000",
    val asked: String = "#000000",
    val askedDim: String = "#000000",
    val outline: String? = null,
    val label: ToggleWord? = null,
)

/** One state's look of a Toggle Button, relative to it (lib/toggle-button-shape.ts). */
@Serializable
data class ToggleLook(
    val normal: ButtonFace = ButtonFace(),
    val pressed: ButtonFace = ButtonFace(),
    val label: String = "",
    val textX: Int = 0,
    val baseline: Int = 0,
    val clipX: Int = 0,
    val clipW: Int = 0,
    val icon: ButtonIconBox? = null,
    val second: ToggleSecond? = null,
    val light: ToggleLight? = null,
)

/** One face of a button: radius, fill (null: none), ring (null: none), ink. */
@Serializable
data class ButtonFace(
    val r: Int = 0,
    val fill: String? = null,
    val outline: String? = null,
    val ink: String = "#000000",
)

/** Where a button's icon goes, relative to the button. */
@Serializable
data class ButtonIconBox(val x: Int = 0, val y: Int = 0, val size: Int = 0)

/** A button's look as the designer worked it out, relative to the button. */
@Serializable
data class ButtonLook(
    val normal: ButtonFace = ButtonFace(),
    val pressed: ButtonFace = ButtonFace(),
    val textX: Int = 0,
    val baseline: Int = 0,
    val clipX: Int = 0,
    val clipW: Int = 0,
    val icon: ButtonIconBox? = null,
)
