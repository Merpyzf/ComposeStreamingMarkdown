package com.zhijian.composestreamingmarkdown.stability

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.writeText
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject

fun main(arguments: Array<String>) {
    require(arguments.isNotEmpty()) { Usage }
    val command = arguments.first()
    val options = CommandOptions(arguments.drop(1))
    val root = projectRoot(options.path("--root"))
    when (command) {
        "validate" -> validate(root, options)
        "mutate" -> mutate(root, options)
        "verify" -> verify(root, options)
        "minimize" -> minimize(root, options)
        "promote" -> promote(root, options)
        "worker" -> runStabilityWorker(
            corpusDirectory = options.requiredPath("--corpus"),
            manifest = options.requiredPath("--manifest"),
        )
        else -> error(Usage)
    }
}

private fun validate(root: Path, options: CommandOptions) {
    val directory = options.path("--corpus") ?: acceptedCorpus(root)
    val cases = StabilityCorpusStore().load(directory)
    val issues = StabilityCorpusValidator().validate(cases)
    println(summaryJson("validate", cases.size, issues.size))
    require(issues.isEmpty()) { "Corpus validation failed" }
}

private fun mutate(root: Path, options: CommandOptions) {
    val directory = options.path("--corpus") ?: acceptedCorpus(root)
    val output = options.path("--output") ?: root.resolve("stability-lab/build/replay-plans")
    output.createDirectories()
    val mutator = DeterministicMarkdownMutator()
    val cases = StabilityCorpusStore().load(directory)
    cases.forEach { case ->
        val plans = mutator.plansFor(case)
        val encoded = buildJsonObject {
            put("caseId", JsonPrimitive(case.id))
            put("sourceSha256", JsonPrimitive(case.sourceSha256))
            put("plans", buildJsonArray {
                plans.forEach { plan -> add(plan.toJson()) }
            })
        }
        output.resolve("${case.id}.replays.json").writeText(
            PrettyJson.encodeToString(JsonObject.serializer(), encoded),
        )
    }
    println(summaryJson("mutate", cases.size * 50, 0))
}

private fun verify(root: Path, options: CommandOptions) {
    val profile = options.string("--profile") ?: "quick"
    val profileMaximum = when (profile) {
        "quick" -> 1_000
        "nightly", "release" -> Int.MAX_VALUE
        else -> error("Unknown verification profile")
    }
    val maximumCases = options.int("--max-cases", profileMaximum)
    val corpus = options.path("--corpus") ?: acceptedCorpus(root)
    val work = options.path("--work") ?: root.resolve("stability-lab/build/isolated-workers")
    val summary = IsolatedStabilityRunner().run(corpus, work, maximumCases)
    work.createDirectories()
    work.resolve("failures.jsonl").writeText(
        summary.failures.joinToString("\n") { failure ->
            Json.encodeToString(
                JsonObject.serializer(),
                buildJsonObject {
                    put("caseId", JsonPrimitive(failure.caseId))
                    put("replayPlanId", JsonPrimitive(failure.replayPlanId))
                    put("category", JsonPrimitive(failure.category.name))
                    put("parser", JsonPrimitive(failure.parser?.name.orEmpty()))
                },
            )
        },
    )
    println(summaryJson("verify", summary.executedCases, summary.failures.size))
    require(summary.failures.isEmpty()) { "Stability verification found reproducible failures" }
}

private fun minimize(root: Path, options: CommandOptions) = runBlocking {
    val corpusDirectory = options.path("--corpus") ?: acceptedCorpus(root)
    val caseId = options.requiredString("--case")
    val planIndex = options.int("--plan-index", 0)
    val case = StabilityCorpusStore().loadCase(corpusDirectory, caseId)
    val plan = DeterministicMarkdownMutator().plansFor(case)[planIndex]
    val minimized = StabilityFailureMinimizer().minimize(case, plan)
    val output = options.path("--output") ?: root.resolve("stability-lab/build/minimized")
    StabilityCorpusStore().write(output, minimized.case)
    output.createDirectories()
    output.resolve("${minimized.case.id}.replay.json").writeText(
        PrettyJson.encodeToString(JsonObject.serializer(), minimized.replayPlan.toJson()),
    )
    println(summaryJson("minimize", 1, 0))
}

private fun promote(root: Path, options: CommandOptions) {
    val source = options.path("--source") ?: root.resolve("stability-lab/build/minimized")
    val target = options.path("--target") ?: acceptedCorpus(root)
    StabilityCorpusStore().promote(source, target, options.requiredString("--case"))
    println(summaryJson("promote", 1, 0))
}

private fun StreamingReplayPlan.toJson(): JsonObject = buildJsonObject {
    put("id", JsonPrimitive(id))
    put("transport", JsonPrimitive(transport.name))
    put("chunking", JsonPrimitive(chunking.name))
    put("cadenceMillis", JsonPrimitive(cadenceMillis))
    put("finalization", JsonPrimitive(finalization.name))
    put("lifecycleSteps", buildJsonArray {
        lifecycleSteps.forEach { add(JsonPrimitive(it.name)) }
    })
    put("seed", JsonPrimitive(seed))
    put("sourceMutation", JsonPrimitive(sourceMutation.name))
}

private fun summaryJson(command: String, cases: Int, failures: Int): String =
    Json.encodeToString(
        JsonObject.serializer(),
        buildJsonObject {
            put("command", JsonPrimitive(command))
            put("cases", JsonPrimitive(cases))
            put("failures", JsonPrimitive(failures))
        },
    )

private fun acceptedCorpus(root: Path): Path =
    root.resolve("stability-lab/src/main/resources/corpus/accepted")

private fun projectRoot(explicit: Path?): Path {
    if (explicit != null) return explicit.toAbsolutePath().normalize()
    var candidate = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize()
    while (!candidate.resolve("settings.gradle.kts").exists()) {
        candidate = candidate.parent ?: error("Cannot locate the project root")
    }
    return candidate
}

private class CommandOptions(arguments: List<String>) {
    private val values = buildMap {
        var index = 0
        while (index < arguments.size) {
            val name = arguments[index]
            require(name.startsWith("--")) { "Unexpected command argument" }
            require(index + 1 < arguments.size) { "Missing command value" }
            put(name, arguments[index + 1])
            index += 2
        }
    }

    fun string(name: String): String? = values[name]
    fun requiredString(name: String): String = requireNotNull(string(name)) { "Missing $name" }
    fun int(name: String, default: Int): Int = string(name)?.toInt() ?: default
    fun path(name: String): Path? = string(name)?.let(Path::of)
    fun requiredPath(name: String): Path = Path.of(requiredString(name))
}

private val PrettyJson = Json { prettyPrint = true }

private const val Usage = """
Usage: stability-lab <validate|mutate|verify|minimize|promote> [options]
All corpus inputs are committed, deterministic fixtures or minimized local regressions.
"""
