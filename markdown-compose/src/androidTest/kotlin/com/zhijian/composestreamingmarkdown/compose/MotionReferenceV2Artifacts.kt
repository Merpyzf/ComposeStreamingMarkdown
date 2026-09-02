package com.zhijian.composestreamingmarkdown.compose

import android.os.Build
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/** Device-side writer used only by the opt-in Motion Reference v2 capture run. */
internal object MotionReferenceV2Artifacts {
    private const val ArgumentName = "motionReferenceV2"
    private const val RootDirectoryName = "motion-reference-v2"

    val isEnabled: Boolean
        get() = InstrumentationRegistry.getArguments().getString(ArgumentName) == "true"

    fun writeFrame(
        scenario: String,
        checkpointMillis: Long,
        image: ImageBitmap,
    ) {
        if (!isEnabled) return
        val directory = File(rootDirectory(), scenario).apply { mkdirs() }
        val output = File(directory, "%04dms.png".format(checkpointMillis))
        FileOutputStream(output).use { stream ->
            check(image.asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, stream)) {
                "Failed to encode ${output.absolutePath}"
            }
        }
        File(directory, "%04dms.sha256".format(checkpointMillis)).writeText(
            output.sha256() + "\n",
        )
    }

    fun writeScenario(
        scenario: String,
        checkpointsMillis: List<Long>,
        parameters: Map<String, String>,
    ) {
        if (!isEnabled) return
        val directory = File(rootDirectory(), scenario).apply { mkdirs() }
        val fields = linkedMapOf<String, Any>(
            "scenario" to scenario,
            "checkpointsMillis" to checkpointsMillis,
            "parameters" to parameters,
        )
        File(directory, "scenario.json").writeText(fields.toJson() + "\n")
    }

    private fun rootDirectory(): File {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.context
        val root = checkNotNull(context.getExternalFilesDir(null)) {
            "External files directory is unavailable for Motion Reference v2 capture"
        }.resolve(RootDirectoryName)
        root.mkdirs()
        val target = instrumentation.targetContext
        val configuration = target.resources.configuration
        val metrics = target.resources.displayMetrics
        val device = linkedMapOf<String, Any>(
            "schemaVersion" to 2,
            "fingerprint" to Build.FINGERPRINT,
            "manufacturer" to Build.MANUFACTURER,
            "model" to Build.MODEL,
            "sdkInt" to Build.VERSION.SDK_INT,
            "density" to metrics.density.toString(),
            "densityDpi" to metrics.densityDpi,
            "fontScale" to configuration.fontScale.toString(),
            "uiMode" to configuration.uiMode,
            "testPackage" to context.packageName,
            "targetPackage" to target.packageName,
        )
        File(root, "device.json").writeText(device.toJson() + "\n")
        return root
    }
}

private fun File.sha256(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    inputStream().buffered().use { input ->
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { byte -> "%02x".format(byte) }
}

private fun Any?.toJson(): String = when (this) {
    null -> "null"
    is String -> "\"${jsonEscape()}\""
    is Number, is Boolean -> toString()
    is Map<*, *> -> entries.joinToString(prefix = "{", postfix = "}") { (key, value) ->
        "\"${key.toString().jsonEscape()}\":${value.toJson()}"
    }
    is Iterable<*> -> joinToString(prefix = "[", postfix = "]") { value -> value.toJson() }
    else -> error("Unsupported JSON value ${this::class}")
}

private fun String.jsonEscape(): String = buildString(length + 8) {
    this@jsonEscape.forEach { character ->
        when (character) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> append(character)
        }
    }
}
