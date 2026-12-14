package it.dal.heyjarvis

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.io.Closeable
import java.nio.FloatBuffer

/**
 * Pipeline openWakeWord in streaming:
 * audio 16 kHz -> melspectrogram.onnx -> embedding_model.onnx -> hey_jarvis.onnx
 * Ogni chiamata a process() riceve 1280 campioni (80 ms) e restituisce il punteggio 0..1.
 */
class WakeWordDetector(context: Context) : Closeable {

    companion object {
        const val CHUNK = 1280          // 80 ms a 16 kHz
        private const val CONTEXT = 480 // 3 hop da 160 campioni, come in openWakeWord
        private const val MEL_BINS = 32
        private const val MEL_WINDOW = 76
        private const val EMB_SIZE = 96
        private const val EMB_WINDOW = 16
    }

    private val env = OrtEnvironment.getEnvironment()
    private val opts = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(1)
        setInterOpNumThreads(1)
    }
    private val melSession = env.createSession(readAsset(context, "melspectrogram.onnx"), opts)
    private val embSession = env.createSession(readAsset(context, "embedding_model.onnx"), opts)
    private val wakeSession = env.createSession(readAsset(context, "hey_jarvis.onnx"), opts)

    private val melIn = melSession.inputNames.first()
    private val embIn = embSession.inputNames.first()
    private val wakeIn = wakeSession.inputNames.first()

    private val tail = FloatArray(CONTEXT)
    private val melFrames = ArrayDeque<FloatArray>()
    private val embeddings = ArrayDeque<FloatArray>()

    init {
        reset()
    }

    fun reset() {
        tail.fill(0f)
        melFrames.clear()
        embeddings.clear()
        repeat(MEL_WINDOW) { melFrames.addLast(FloatArray(MEL_BINS) { 1f }) }
    }

    /** chunk: esattamente 1280 campioni PCM 16 bit. */
    fun process(chunk: ShortArray): Float {
        // 1) Melspectrogram su (contesto precedente + nuovo blocco), valori int16 come float
        val audio = FloatArray(CONTEXT + CHUNK)
        System.arraycopy(tail, 0, audio, 0, CONTEXT)
        for (i in 0 until CHUNK) audio[CONTEXT + i] = chunk[i].toFloat()
        System.arraycopy(audio, CHUNK, tail, 0, CONTEXT)

        val melOut = run(melSession, melIn, audio, longArrayOf(1, audio.size.toLong()))
        val frames = melOut.size / MEL_BINS
        for (f in 0 until frames) {
            val frame = FloatArray(MEL_BINS) { b -> melOut[f * MEL_BINS + b] / 10f + 2f }
            melFrames.addLast(frame)
        }
        while (melFrames.size > MEL_WINDOW) melFrames.removeFirst()

        // 2) Embedding sulle ultime 76 finestre mel
        val embInput = FloatArray(MEL_WINDOW * MEL_BINS)
        var k = 0
        for (frame in melFrames) for (v in frame) embInput[k++] = v
        val emb = run(embSession, embIn, embInput, longArrayOf(1, MEL_WINDOW.toLong(), MEL_BINS.toLong(), 1))
        embeddings.addLast(emb.copyOf(EMB_SIZE))
        while (embeddings.size > EMB_WINDOW) embeddings.removeFirst()
        if (embeddings.size < EMB_WINDOW) return 0f

        // 3) Modello "hey jarvis" sugli ultimi 16 embedding
        val wakeInput = FloatArray(EMB_WINDOW * EMB_SIZE)
        k = 0
        for (e in embeddings) for (v in e) wakeInput[k++] = v
        val score = run(wakeSession, wakeIn, wakeInput, longArrayOf(1, EMB_WINDOW.toLong(), EMB_SIZE.toLong()))
        return score.firstOrNull() ?: 0f
    }

    private fun run(session: OrtSession, inputName: String, data: FloatArray, shape: LongArray): FloatArray {
        OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape).use { input ->
            session.run(mapOf(inputName to input)).use { result ->
                val out = result.get(0) as OnnxTensor
                val buf = out.floatBuffer
                val arr = FloatArray(buf.remaining())
                buf.get(arr)
                return arr
            }
        }
    }

    private fun readAsset(context: Context, name: String): ByteArray =
        context.assets.open(name).use { it.readBytes() }

    override fun close() {
        melSession.close()
        embSession.close()
        wakeSession.close()
        opts.close()
    }
}
