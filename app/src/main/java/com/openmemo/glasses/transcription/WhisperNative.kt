package com.openmemo.glasses.transcription

/** whisper.cpp through JNI (app/src/main/cpp). One context per loaded model; not thread-safe. */
object WhisperNative {
    init {
        System.loadLibrary("openmemo_whisper")
    }

    /** Called from native code during [transcribe]. */
    interface Listener {
        fun onProgress(percent: Int)
        fun isCancelled(): Boolean
    }

    /** Returns 0 when the model can't be loaded. */
    external fun init(modelPath: String): Long
    external fun free(ctx: Long)

    /** 16 kHz mono samples in [-1, 1]. Returns UTF-8 "[hh:mm:ss] text" lines, or null on failure/cancel. */
    external fun transcribe(ctx: Long, samples: FloatArray, language: String, threads: Int, offsetSec: Int, listener: Listener): ByteArray?
}
