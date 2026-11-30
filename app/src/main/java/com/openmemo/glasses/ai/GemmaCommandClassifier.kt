package com.openmemo.glasses.ai

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.google.ai.edge.localagents.rag.models.EmbedData
import com.google.ai.edge.localagents.rag.models.EmbeddingRequest
import com.google.ai.edge.localagents.rag.models.GemmaEmbeddingModel
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class CommandModelState { NOT_INSTALLED, LOADING, READY, FAILED }

data class CommandModelStatus(val state: CommandModelState, val error: String = "")

/**
 * Understands short spoken commands on the phone with EmbeddingGemma: the sentence is embedded and
 * compared with [CommandExamples]. Model files come from huggingface.co/litert-community/embeddinggemma-300m
 * and are imported by the user (the model is gated by Google's license).
 */
class GemmaCommandClassifier(private val context: Context) {
    private val dir = File(context.filesDir, "models/embeddinggemma")
    val modelFile = File(dir, "model.tflite")
    val tokenizerFile = File(dir, "sentencepiece.model")
    private var model: GemmaEmbeddingModel? = null
    private var examples: List<Pair<VoiceCommand, FloatArray>>? = null

    fun isInstalled() = modelFile.exists() && tokenizerFile.exists()

    private val _status = MutableStateFlow(
        CommandModelStatus(if (isInstalled()) CommandModelState.LOADING else CommandModelState.NOT_INSTALLED)
    )
    val status: StateFlow<CommandModelStatus> = _status.asStateFlow()

    /** Copies picked files: a .tflite becomes the model, sentencepiece.model the tokenizer. Returns what was imported. */
    fun import(uris: List<Uri>): List<String> {
        dir.mkdirs()
        val imported = uris.mapNotNull { uri ->
            val name = displayName(uri)
            val target = when {
                name.endsWith(".tflite") -> modelFile
                name.endsWith(".model") -> tokenizerFile
                else -> return@mapNotNull null
            }
            context.contentResolver.openInputStream(uri)!!.use { input -> target.outputStream().use { input.copyTo(it) } }
            close()
            name
        }
        if (isInstalled()) warmUpInBackground()
        return imported
    }

    /** Blocking (the first call loads the model, several seconds; see [warmUp]). Returns the spoken command or null. */
    @Synchronized
    fun classify(text: String): VoiceCommand? {
        val started = System.currentTimeMillis()
        val (closest, score) = tracked {
            val m = loadedModel()
            CommandExamples.best(embedAll(m, listOf(text)).single(), loadedExamples(m))
        }
        val result = closest.takeIf { score >= CommandExamples.THRESHOLD }
        Log.i(TAG, "\"$text\" -> ${result ?: "no command"} (closest $closest ${"%.2f".format(score)}) in ${System.currentTimeMillis() - started} ms")
        return result
    }

    /** Loads the model ahead of the first command; the outcome shows in [status]. */
    fun warmUpInBackground() {
        // The failure is already logged and published by [tracked]; it must not take the app down.
        thread(name = "gemma-warmup") { runCatching { warmUp() } }
    }

    @Synchronized
    private fun warmUp() {
        val started = System.currentTimeMillis()
        _status.value = CommandModelStatus(CommandModelState.LOADING)
        tracked { loadedExamples(loadedModel()) }
        Log.i(TAG, "model ready in ${System.currentTimeMillis() - started} ms")
    }

    private fun <T> tracked(block: () -> T): T = runCatching(block)
        .onSuccess { _status.value = CommandModelStatus(CommandModelState.READY) }
        .onFailure {
            Log.e(TAG, "command model failed", it)
            _status.value = CommandModelStatus(CommandModelState.FAILED, it.message ?: it.javaClass.simpleName)
        }
        .getOrThrow()

    private fun loadedModel() = model ?: GemmaEmbeddingModel(modelFile.path, tokenizerFile.path, false).also { model = it }

    /** Example vectors, cached on disk (they only change with the model or the example phrases). */
    private fun loadedExamples(m: GemmaEmbeddingModel): List<Pair<VoiceCommand, FloatArray>> {
        examples?.let { return it }
        val pairs = CommandExamples.COMMANDS.flatMap { c -> c.examples.map { c.command to it } }
        val cache = File(dir, "examples-${(pairs.toString() + modelFile.length()).hashCode()}.bin")
        val vectors = if (cache.exists()) readVectors(cache, pairs.size) else embedAll(m, pairs.map { it.second }).also { writeVectors(cache, it) }
        return pairs.zip(vectors) { (command, _), v -> command to v }.also { examples = it }
    }

    private fun writeVectors(file: File, vectors: List<FloatArray>) {
        dir.listFiles { f -> f.name.startsWith("examples-") }?.forEach { it.delete() }
        DataOutputStream(file.outputStream().buffered()).use { out ->
            out.writeInt(vectors.first().size)
            vectors.forEach { v -> v.forEach(out::writeFloat) }
        }
    }

    private fun readVectors(file: File, count: Int): List<FloatArray> =
        DataInputStream(file.inputStream().buffered()).use { input ->
            val size = input.readInt()
            List(count) { FloatArray(size) { input.readFloat() } }
        }

    @Synchronized
    fun close() {
        model = null
        examples = null
    }

    private fun embedAll(m: GemmaEmbeddingModel, texts: List<String>): List<FloatArray> {
        val request = EmbeddingRequest.create(texts.map { EmbedData.create(it, EmbedData.TaskType.SEMANTIC_SIMILARITY) })
        return m.getBatchEmbeddings(request).get().map { v -> v.toFloatArray() }
    }

    private fun displayName(uri: Uri): String =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)!!.use {
            it.moveToFirst()
            it.getString(0)
        }

    private companion object {
        const val TAG = "OpenMemoCommands"
    }
}
