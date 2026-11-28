package com.schaltli.android.data

import android.content.Context
import android.net.Uri
import java.io.File
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import com.schaltli.android.ddf.DeviceIdentity

/**
 * Owns the currently-imported project bundle (the .zip exported by the
 * designer's `lib/android-export.ts`): extracting it to app-internal
 * storage, parsing `project.json`, and resolving the other bundle-relative
 * asset paths under `assets/` (PNG backgrounds, TTF fonts, icon SVGs) that
 * the renderer (M4) needs.
 */
class ProjectRepository(private val context: Context) {
    private val projectDir = File(context.filesDir, "project")

    // Something to say about the project just installed (a project made for
    // another phone): shown once, as a toast.
    private val _notices = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 1)
    val notices: kotlinx.coroutines.flow.SharedFlow<String> = _notices
    private val json = Json { ignoreUnknownKeys = true }

    private val _project = MutableStateFlow<Project?>(null)
    val project: StateFlow<Project?> = _project.asStateFlow()

    private val _darkProject = MutableStateFlow<Project?>(null)

    /**
     * The same project as it is drawn while the installation's theme is dark
     * ([darkVariantOf]): decoded once per load, beside [project], so that a
     * flip of `schaltli/state/theme` is a choice between two ready projects
     * and not a re-parse. Equal to [project] where the bundle carries no dark
     * fields.
     */
    val darkProject: StateFlow<Project?> = _darkProject.asStateFlow()

    private val _installation = MutableStateFlow(0L)

    /**
     * Counts installations, and is the reason anything drawn from a bundle
     * file gets looked at again after a deploy.
     *
     * [project] alone cannot say. A StateFlow drops a value equal to the one
     * it holds, so re-installing a project whose project.json is unchanged
     * emits nothing at all - and a bundle can change without its project.json
     * changing, because the background PNG is a separate file. This counter
     * changes on every install, whatever is in the zip.
     */
    val installation: StateFlow<Long> = _installation.asStateFlow()

    init {
        loadFromDisk()
    }

    /** Extracts [uri] (a bundle .zip picked via Storage Access Framework) and loads it. */
    suspend fun importBundle(uri: Uri): Result<Project> = withContext(Dispatchers.IO) {
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: return@withContext Result.failure(IllegalStateException("Could not open the selected file"))
            val bytes = input.use { it.readBytes() }
            bytes.inputStream().use { unpackAndSwap(it) }.also { if (it.isSuccess) keepBundle(bytes) }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * The same thing for a bundle that arrived over the air rather than
     * through the file picker - a deploy from the designer
     * (docs/2026-09-21-android-self-announce.md in that repo).
     */
    suspend fun importBytes(bytes: ByteArray): Result<Project> = withContext(Dispatchers.IO) {
        try {
            bytes.inputStream().use { unpackAndSwap(it) }.also { if (it.isSuccess) keepBundle(bytes) }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // The bundle installed last, as it arrived: the copy the designer's
    // «recover» dialog asks for on recovery/get (device contract §4), like
    // every board's RECOVERY_PROJECT_PATH. Written beside and renamed, so a
    // crash halfway leaves the copy before it.
    private val bundleFile = File(context.filesDir, "project.bundle.zip")

    private fun keepBundle(bytes: ByteArray) {
        try {
            val incoming = File(context.filesDir, "project.bundle.incoming")
            incoming.writeBytes(bytes)
            if (!incoming.renameTo(bundleFile)) {
                bundleFile.delete()
                incoming.renameTo(bundleFile)
            }
        } catch (e: Exception) {
            android.util.Log.w("ProjectRepository", "could not keep the bundle for recovery", e)
        }
    }

    /** The bundle installed last, or null when there is none (an app installed before 0.12.0 kept none). */
    fun recoveryBundle(): ByteArray? = bundleFile.takeIf { it.isFile }?.readBytes()

    /**
     * Unpacks a bundle beside the live one and only then lets it take its
     * place.
     *
     * Never into the directory being drawn from: a deploy lands while
     * somebody is looking at the screen, and a half-written project is a
     * screen of missing icons and a parse error. The swap is two renames -
     * as close to atomic as a filesystem gets - so the worst interruption
     * leaves either the old project or the new one, never half of each.
     *
     * Staging is emptied first rather than merged into, because a smaller
     * new bundle must not leave stale files that an old project.json used to
     * reference.
     */
    private fun unpackAndSwap(input: java.io.InputStream): Result<Project> {
        val staging = File(context.filesDir, "project.incoming")
        val previous = File(context.filesDir, "project.previous")
        if (staging.exists()) staging.deleteRecursively()
        staging.mkdirs()

        ZipInputStream(input).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val outFile = File(staging, entry.name)
                    // A zip entry naming its way out of the directory it is
                    // unpacked into is the oldest trick there is, and this
                    // one arrives over the network now.
                    if (!outFile.canonicalPath.startsWith(staging.canonicalPath + File.separator)) {
                        staging.deleteRecursively()
                        return Result.failure(IllegalStateException("Bundle entry escapes the project directory"))
                    }
                    outFile.parentFile?.mkdirs()
                    outFile.outputStream().use { out -> zip.copyTo(out) }
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }

        if (!File(staging, "project.json").exists()) {
            staging.deleteRecursively()
            return Result.failure(IllegalStateException("Bundle has no project.json"))
        }

        // Made for this phone? A board's export (no "platform", or another
        // one) is refused, with the way to the right one; one made for another
        // phone loads, and says so. Until 2026-10-10 either was drawn as it
        // came: tester Arno loaded a 4.3B export on his tablet and got it
        // small, on its side and without its buttons, with no word why
        // (schaltli-android#3).
        val header = try {
            json.parseToJsonElement(File(staging, "project.json").readText()).jsonObject
        } catch (e: Exception) {
            null
        }
        fun field(name: String) = header?.get(name)?.jsonPrimitive?.contentOrNull
        if (header != null && field("platform") != "android") {
            staging.deleteRecursively()
            val target = field("deviceId")?.let { "\"$it\"" } ?: "a board"
            return Result.failure(
                IllegalStateException(
                    "This file is a project exported for $target, not for this phone. In the designer, choose this phone " +
                        "under Settings › Device (or Switch this project to it in Deploy to Device), then send it with Deploy to Device.",
                ),
            )
        }
        val madeFor = field("deviceId")
        val notice = if (madeFor != null && madeFor != DeviceIdentity.deviceId(context)) {
            "This project was made for \"${field("deviceName") ?: madeFor}\", not this phone. It may not fit its screen."
        } else {
            null
        }

        if (previous.exists()) previous.deleteRecursively()
        if (projectDir.exists() && !projectDir.renameTo(previous)) {
            staging.deleteRecursively()
            return Result.failure(IllegalStateException("Could not put the running project aside"))
        }
        if (!staging.renameTo(projectDir)) {
            // Put back what was there: better the old project than none.
            previous.renameTo(projectDir)
            staging.deleteRecursively()
            return Result.failure(IllegalStateException("Could not install the new project"))
        }
        previous.deleteRecursively()

        val loaded = loadFromDisk() ?: return Result.failure(IllegalStateException("Bundle has no project.json"))
        notice?.let { _notices.tryEmit(it) }
        // After loadFromDisk, so that anything watching both sees the new
        // project rather than the old one under a new number.
        _installation.value += 1
        return Result.success(loaded)
    }

    /**
     * No project any more, as after a fresh install: the device settings'
     * main page shows (the designer's docs/2026-11-18-device-settings.md).
     * Only the test interface asks for it, so HIL can start from there.
     */
    suspend fun forget() = withContext(Dispatchers.IO) {
        projectDir.deleteRecursively()
        bundleFile.delete()
        loadFromDisk()
        _installation.value += 1
    }

    /** Absolute [File] for a bundle-relative path from project.json (e.g. "assets/screen-1.png"). */
    fun assetFile(relativePath: String): File = File(projectDir, relativePath)

    private fun loadFromDisk(): Project? {
        val projectJsonFile = File(projectDir, "project.json")
        if (!projectJsonFile.exists()) {
            _darkProject.value = null
            _project.value = null
            return null
        }
        return try {
            val element = json.parseToJsonElement(projectJsonFile.readText())
            val parsed = json.decodeFromJsonElement(Project.serializer(), element)
            // Dark first: whoever reacts to a new [project] finds its dark
            // twin already there.
            _darkProject.value = json.decodeFromJsonElement(Project.serializer(), darkVariantOf(element))
            _project.value = parsed
            parsed
        } catch (e: Exception) {
            _darkProject.value = null
            _project.value = null
            null
        }
    }
}
