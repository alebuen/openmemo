package com.openmemo.glasses.ai

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.google.ai.edge.localagents.rag.models.EmbedData
import com.google.ai.edge.localagents.rag.models.EmbeddingRequest
import com.google.ai.edge.localagents.rag.models.GemmaEmbeddingModel
import java.io.File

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
    private var examples: List<Pair<String, FloatArray>>? = null

    fun isInstalled() = modelFile.exists() && tokenizerFile.exists()

    /** Copies picked files: a .tflite becomes the model, sentencepiece.model the tokenizer. Returns what was imported. */
    fun import(uris: List<Uri>): List<String> {
        dir.mkdirs()
        return uris.mapNotNull { uri ->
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
    }

    /** Blocking (first call loads the model, about a second). Returns a canonical command phrase or null. */
    @Synchronized
    fun classify(text: String): String? {
        val started = System.currentTimeMillis()
        val m = model ?: GemmaEmbeddingModel(modelFile.path, tokenizerFile.path, false).also { model = it }
        val ex = examples ?: CommandExamples.COMMANDS.flatMap { c -> c.examples.map { c.canonical to it } }.let { pairs ->
            val vectors = embedAll(m, pairs.map { it.second })
            pairs.zip(vectors) { (canonical, _), v -> canonical to v }
        }.also { examples = it }
        val (closest, score) = CommandExamples.best(embedAll(m, listOf(text)).single(), ex)
        val result = closest.takeIf { score >= CommandExamples.THRESHOLD }
        Log.i(TAG, "\"$text\" -> ${result ?: "no command"} (closest $closest ${"%.2f".format(score)}) in ${System.currentTimeMillis() - started} ms")
        return result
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
