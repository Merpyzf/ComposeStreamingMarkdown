package com.zhijian.composestreamingmarkdown.stability

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class StabilityCorpusStore(
    private val json: Json = Json { prettyPrint = true },
) {
    fun load(directory: Path): List<StabilityCorpusCase> {
        if (!directory.exists() || !directory.isDirectory()) return emptyList()
        return Files.list(directory).use { paths ->
            paths.filter { it.name.endsWith(MetadataSuffix) }
                .sorted()
                .map { metadataPath -> loadCase(directory, metadataPath) }
                .toList()
        }
    }

    fun loadCase(directory: Path, id: String): StabilityCorpusCase =
        loadCase(directory, directory.resolve("$id$MetadataSuffix"))

    fun write(directory: Path, case: StabilityCorpusCase) {
        directory.createDirectories()
        val sourcePath = safeResolve(directory, "${case.id}.md")
        val metadataPath = safeResolve(directory, "${case.id}$MetadataSuffix")
        sourcePath.writeText(case.markdown)
        metadataPath.writeText(json.encodeToString(JsonObject.serializer(), case.toMetadataJson()))
    }

    fun promote(sourceDirectory: Path, acceptedDirectory: Path, id: String) {
        val case = loadCase(sourceDirectory, id)
        acceptedDirectory.createDirectories()
        val source = safeResolve(sourceDirectory, "${case.id}.md")
        val metadata = safeResolve(sourceDirectory, "${case.id}$MetadataSuffix")
        Files.copy(
            source,
            safeResolve(acceptedDirectory, source.fileName.toString()),
            StandardCopyOption.REPLACE_EXISTING,
        )
        Files.copy(
            metadata,
            safeResolve(acceptedDirectory, metadata.fileName.toString()),
            StandardCopyOption.REPLACE_EXISTING,
        )
    }

    private fun loadCase(directory: Path, metadataPath: Path): StabilityCorpusCase {
        val metadata = json.parseToJsonElement(metadataPath.readText()).jsonObject
        val id = metadata.requiredString("id")
        val markdown = safeResolve(directory, "$id.md").readText()
        return StabilityCorpusCase(
            id = id,
            sourceSha256 = metadata.requiredString("sourceSha256"),
            markdown = markdown,
            tags = metadata.requiredArray("tags").map { StabilityTag.valueOf(it.jsonPrimitive.content) }
                .toSet(),
            validity = StabilityCaseValidity.valueOf(metadata.requiredString("validity")),
            origin = StabilityCaseOrigin.valueOf(metadata.requiredString("origin")),
        )
    }

    private fun safeResolve(directory: Path, child: String): Path {
        val normalizedDirectory = directory.toAbsolutePath().normalize()
        val resolved = normalizedDirectory.resolve(child).normalize()
        require(resolved.parent == normalizedDirectory) { "Corpus path escapes its directory" }
        return resolved
    }

    private fun StabilityCorpusCase.toMetadataJson(): JsonObject = buildJsonObject {
        put("id", JsonPrimitive(id))
        put("sourceSha256", JsonPrimitive(sourceSha256))
        put("tags", buildJsonArray {
            tags.sortedBy(StabilityTag::name).forEach { add(JsonPrimitive(it.name)) }
        })
        put("validity", JsonPrimitive(validity.name))
        put("origin", JsonPrimitive(origin.name))
    }

    private fun JsonObject.requiredString(name: String): String =
        requireNotNull(this[name]) { "Missing metadata field: $name" }.jsonPrimitive.content

    private fun JsonObject.requiredArray(name: String): JsonArray =
        requireNotNull(this[name]) { "Missing metadata field: $name" }.jsonArray

    private companion object {
        const val MetadataSuffix = ".metadata.json"
    }
}
