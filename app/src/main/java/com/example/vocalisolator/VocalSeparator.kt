package com.example.vocalisolator

import ai.onnxruntime.*
import android.content.Context
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.*

class VocalSeparator(private val ctx: Context) {

    private val nFft = 6144
    private val hop = 1024
    private val dimF = 2048
    private val dimT = 256
    private val chunk = hop * (dimT - 1)          // samples per chunk
    private val window = FloatArray(nFft) { (0.5 - 0.5 * cos(2 * PI * it / nFft)).toFloat() }

    fun separate(inWav: File, outWav: File, onProgress: (Int) -> Unit) {
        val (left, right) = readWav(inWav)
        val env = OrtEnvironment.getEnvironment()
        val opts = OrtSession.SessionOptions().apply { setIntraOpNumThreads(4) }
        val modelBytes = ctx.assets.open("vocal_model.onnx").readBytes()
        val session = env.createSession(modelBytes, opts)

        val outL = FloatArray(left.size)
        val outR = FloatArray(right.size)
        var pos = 0
        while (pos < left.size) {
            val end = min(pos + chunk, left.size)
            val l = left.copyOfRange(pos, end).copyOf(chunk)   // pad with zeros
            val r = right.copyOfRange(pos, end).copyOf(chunk)

            val specL = stft(l)
            val specR = stft(r)
            val input = packSpec(specL, specR)

            val tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(input),
                longArrayOf(1, 4, dimF.toLong(), dimT.toLong()))
            val result = session.run(mapOf(session.inputNames.first() to tensor))
            val out = (result[0].value as Array<Array<Array<FloatArray>>>)
            tensor.close(); result.close()

            val (vl, vr) = unpackAndInverse(out[0])
            for (i in 0 until (end - pos)) { outL[pos + i] = vl[i]; outR[pos + i] = vr[i] }

            pos += chunk
            onProgress(min(100, pos * 100 / left.size))
        }
        session.close()
        writeWav(outWav, outL, outR)
    }

    // ---- STFT helpers: returns [frames][bins] as (re, im) ----
    private fun stft(x: FloatArray): Array<Array<FloatArray>> {
        val pad = nFft / 2
        val padded = FloatArray(x.size + 2 * pad)
        for (i in padded.indices) {          // reflect padding
            val j = i - pad
            padded[i] = x[when { j < 0 -> -j; j >= x.size -> 2 * x.size - 2 - j; else -> j }]
        }
        val frames = dimT
        return Array(frames) { t ->
            val re = FloatArray(nFft); val im = FloatArray(nFft)
            for (k in 0 until nFft) re[k] = padded[t * hop + k] * window[k]
            fft(re, im, false)
            arrayOf(re.copyOf(dimF), im.copyOf(dimF))
        }
    }

    private fun packSpec(a: Array<Array<FloatArray>>, b: Array<Array<FloatArray>>): FloatArray {
        val out = FloatArray(4 * dimF * dimT)
        for (t in 0 until dimT) for (f in 0 until dimF) {
            out[(0 * dimF + f) * dimT + t] = a[t][0][f]
            out[(1 * dimF + f) * dimT + t] = a[t][1][f]
            out[(2 * dimF + f) * dimT + t] = b[t][0][f]
            out[(3 * dimF + f) * dimT + t] = b[t][1][f]
        }
        return out
    }

    private fun unpackAndInverse(m: Array<Array<FloatArray>>): Pair<FloatArray, FloatArray> {
        fun ch(re: Array<FloatArray>, im: Array<FloatArray>): FloatArray {
            val total = nFft + hop * (dimT - 1)
            val acc = FloatArray(total); val norm = FloatArray(total)
            for (t in 0 until dimT) {
                val r = FloatArray(nFft); val i = FloatArray(nFft)
                for (f in 0 until dimF) { r[f] = re[f][t]; i[f] = im[f][t] }
                for (f in 1 until nFft - dimF + 1) {   // mirror for a real signal
                    val src = nFft - f
                    if (src < dimF) { r[f] = r[src]; i[f] = -i[src] }
                }
                fft(r, i, true)
                for (k in 0 until nFft) {
                    acc[t * hop + k] += r[k] * window[k]
                    norm[t * hop + k] += window[k] * window[k]
                }
            }
            val pad = nFft / 2
            return FloatArray(chunk) { acc[pad + it] / max(norm[pad + it], 1e-8f) }
        }
        return Pair(ch(m[0], m[1]), ch(m[2], m[3]))
    }

    // simple in-place FFT (size must be a power of two or mixed radix; 6144 = 3 * 2048)
        private fun fft(re: FloatArray, im: FloatArray, inverse: Boolean) {
        val n = re.size
        val data = DoubleArray(2 * n)
        for (i in 0 until n) { data[2 * i] = re[i].toDouble(); data[2 * i + 1] = im[i].toDouble() }
        val f = org.jtransforms.fft.DoubleFFT_1D(n.toLong())
        if (inverse) f.complexInverse(data, true) else f.complexForward(data)
        for (i in 0 until n) { re[i] = data[2 * i].toFloat(); im[i] = data[2 * i + 1].toFloat() }
    }
    private fun readWav(f: File): Pair<FloatArray, FloatArray> {
        val b = ByteBuffer.wrap(f.readBytes().copyOfRange(44, f.length().toInt())).order(ByteOrder.LITTLE_ENDIAN)
        val n = b.remaining() / 4
        val l = FloatArray(n); val r = FloatArray(n)
        for (i in 0 until n) { l[i] = b.short / 32768f; r[i] = b.short / 32768f }
        return Pair(l, r)
    }

    private fun writeWav(f: File, l: FloatArray, r: FloatArray) {
        val n = l.size
        val buf = ByteBuffer.allocate(44 + n * 4).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray()).putInt(36 + n * 4).put("WAVEfmt ".toByteArray())
        buf.putInt(16).putShort(1).putShort(2).putInt(44100).putInt(44100 * 4).putShort(4).putShort(16)
        buf.put("data".toByteArray()).putInt(n * 4)
        for (i in 0 until n) {
            buf.putShort((l[i].coerceIn(-1f, 1f) * 32767).toInt().toShort())
            buf.putShort((r[i].coerceIn(-1f, 1f) * 32767).toInt().toShort())
        }
        f.writeBytes(buf.array())
    }
}
