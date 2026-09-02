package com.zhijian.composestreamingmarkdown.stability

import java.io.BufferedReader
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.io.path.createDirectories
import kotlin.io.path.writeLines
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

data class StabilityRunSummary(
    val executedCases: Int,
    val workerCount: Int,
    val failures: List<StabilityVerificationFailure>,
)

class IsolatedStabilityRunner(
    private val corpusStore: StabilityCorpusStore = StabilityCorpusStore(),
    private val mutator: DeterministicMarkdownMutator = DeterministicMarkdownMutator(),
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val timeoutMillis: Long = 3_000,
    private val casesPerWorker: Int = 50,
) {
    fun run(
        corpusDirectory: Path,
        workingDirectory: Path,
        maximumCases: Int = Int.MAX_VALUE,
    ): StabilityRunSummary {
        val corpus = corpusStore.load(corpusDirectory)
        require(corpus.isNotEmpty()) { "No committed corpus cases were found" }
        val workItems = corpus.flatMap { case ->
            mutator.plansFor(case).mapIndexed { planIndex, _ ->
                WorkerItem(case.id, planIndex)
            }
        }.take(maximumCases)
        workingDirectory.createDirectories()
        val failures = mutableListOf<StabilityVerificationFailure>()
        workItems.chunked(casesPerWorker).forEachIndexed { workerIndex, items ->
            failures += runWorker(corpusDirectory, workingDirectory, workerIndex, items)
        }
        return StabilityRunSummary(
            executedCases = workItems.size,
            workerCount = (workItems.size + casesPerWorker - 1) / casesPerWorker,
            failures = failures,
        )
    }

    private fun runWorker(
        corpusDirectory: Path,
        workingDirectory: Path,
        workerIndex: Int,
        items: List<WorkerItem>,
    ): List<StabilityVerificationFailure> {
        val manifest = workingDirectory.resolve("worker-$workerIndex.manifest")
        manifest.writeLines(items.map { "${it.caseId}\t${it.planIndex}" })
        val process = ProcessBuilder(
            javaExecutable(),
            "-Xmx256m",
            "-cp",
            System.getProperty("java.class.path"),
            WorkerMainClass,
            "worker",
            "--corpus",
            corpusDirectory.toAbsolutePath().normalize().toString(),
            "--manifest",
            manifest.toAbsolutePath().normalize().toString(),
        ).redirectErrorStream(true).start()

        val lastHeartbeat = AtomicLong(System.nanoTime())
        val activeCase = AtomicReference(items.firstOrNull())
        val failures = mutableListOf<StabilityVerificationFailure>()
        val outputTail = ArrayDeque<String>()
        val reader = thread(name = "stability-worker-$workerIndex-output", isDaemon = true) {
            process.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    synchronized(outputTail) {
                        if (outputTail.size == MaximumOutputTail) outputTail.removeFirst()
                        outputTail.addLast(line.take(MaximumOutputLineLength))
                    }
                    runCatching { json.parseToJsonElement(line).jsonObject }.getOrNull()
                        ?.let { event ->
                            lastHeartbeat.set(System.nanoTime())
                            val caseId = event["caseId"]?.jsonPrimitive?.content
                            val planIndex = event["planIndex"]?.jsonPrimitive?.content?.toIntOrNull()
                            if (caseId != null && planIndex != null) {
                                activeCase.set(WorkerItem(caseId, planIndex))
                            }
                            event["failures"]?.jsonArray?.forEach { encoded ->
                                failures += encoded.jsonObject.toVerificationFailure()
                            }
                        }
                }
            }
        }

        var timedOut = false
        while (process.isAlive) {
            if (elapsedMillis(lastHeartbeat.get()) > timeoutMillis) {
                timedOut = true
                process.destroyForcibly()
                break
            }
            process.waitFor(50, TimeUnit.MILLISECONDS)
        }
        process.waitFor(1, TimeUnit.SECONDS)
        reader.join(1_000)
        Files.deleteIfExists(manifest)

        val current = activeCase.get()
        if (timedOut && current != null) {
            failures += workerFailure(current, StabilityFailureCategory.Timeout)
        } else if (process.exitValue() != 0 && current != null) {
            failures += workerFailure(current, StabilityFailureCategory.WorkerCrash)
        }
        return failures.distinct()
    }

    private fun JsonObject.toVerificationFailure(): StabilityVerificationFailure =
        StabilityVerificationFailure(
            caseId = getValue("caseId").jsonPrimitive.content,
            replayPlanId = getValue("replayPlanId").jsonPrimitive.content,
            category = StabilityFailureCategory.valueOf(
                getValue("category").jsonPrimitive.content,
            ),
            parser = get("parser")?.jsonPrimitive?.content?.takeIf { it.isNotEmpty() }
                ?.let(StabilityParserKind::valueOf),
        )

    private fun workerFailure(item: WorkerItem, category: StabilityFailureCategory) =
        StabilityVerificationFailure(
            caseId = item.caseId,
            replayPlanId = "plan-index-${item.planIndex}",
            category = category,
        )

    private fun elapsedMillis(startNanos: Long): Long =
        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)

    private fun javaExecutable(): String = Path.of(
        System.getProperty("java.home"),
        "bin",
        if (System.getProperty("os.name").startsWith("Windows")) "java.exe" else "java",
    ).toString()

    private data class WorkerItem(val caseId: String, val planIndex: Int)

    private companion object {
        const val WorkerMainClass =
            "com.zhijian.composestreamingmarkdown.stability.StabilityLabMainKt"
        const val MaximumOutputTail = 32
        const val MaximumOutputLineLength = 2_048
    }
}

internal fun runStabilityWorker(corpusDirectory: Path, manifest: Path): Nothing {
    val store = StabilityCorpusStore()
    val mutator = DeterministicMarkdownMutator()
    val verifier = StabilityInvariantVerifier(mutator)
    val cases = store.load(corpusDirectory).associateBy(StabilityCorpusCase::id)
    Files.readAllLines(manifest).forEach { line ->
        val fields = line.split('\t')
        require(fields.size == 2) { "Invalid worker manifest" }
        val case = requireNotNull(cases[fields[0]]) { "Unknown corpus case" }
        val planIndex = fields[1].toInt()
        val plan = mutator.plansFor(case)[planIndex]
        println(heartbeatJson("start", case.id, planIndex))
        System.out.flush()
        val failures = runBlocking { verifier.verify(case, plan) }
        println(heartbeatJson("end", case.id, planIndex, failures))
        System.out.flush()
    }
    kotlin.system.exitProcess(0)
}

private fun heartbeatJson(
    event: String,
    caseId: String,
    planIndex: Int,
    failures: List<StabilityVerificationFailure> = emptyList(),
): String = Json.encodeToString(
    JsonObject.serializer(),
    buildJsonObject {
        put("event", JsonPrimitive(event))
        put("caseId", JsonPrimitive(caseId))
        put("planIndex", JsonPrimitive(planIndex))
        put("failures", buildJsonArray {
            failures.forEach { failure ->
                add(buildJsonObject {
                    put("caseId", JsonPrimitive(failure.caseId))
                    put("replayPlanId", JsonPrimitive(failure.replayPlanId))
                    put("category", JsonPrimitive(failure.category.name))
                    put("parser", JsonPrimitive(failure.parser?.name.orEmpty()))
                })
            }
        })
    },
)
