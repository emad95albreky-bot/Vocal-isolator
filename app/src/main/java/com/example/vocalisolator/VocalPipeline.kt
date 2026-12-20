package com.example.vocalisolator

import android.content.Context
import android.net.Uri
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import java.io.File

class VocalPipeline(private val ctx: Context) {

    fun run(uri: Uri, isVideo: Boolean, onProgress: (Int, String) -> Unit): File {
        val work = File(ctx.cacheDir, "work").apply { deleteRecursively(); mkdirs() }

        // Step 1: copy the picked file into the app folder
        onProgress(2, "Reading file...")
        val input = File(work, if (isVideo) "in.mp4" else "in.media")
        ctx.contentResolver.openInputStream(uri)!!.use { src ->
            input.outputStream().use { dst -> src.copyTo(dst) }
        }

        // Step 2: extract audio as 44.1 kHz stereo WAV
        onProgress(8, "Extracting audio...")
        val wavIn = File(work, "audio.wav")
        ffmpeg("-y -i ${input.path} -vn -ac 2 -ar 44100 -c:a pcm_s16le ${wavIn.path}")

        // Step 3: remove the music with the AI model
        val wavVocals = File(work, "vocals.wav")
        VocalSeparator(ctx).separate(wavIn, wavVocals) { p ->
            onProgress(10 + (p * 0.8).toInt(), "Removing music... $p%")
        }

        // Step 4: save the result
        onProgress(92, "Saving...")
        val outDir = ctx.getExternalFilesDir("output")!!.apply { mkdirs() }
        return if (isVideo) {
            val out = File(outDir, "vocals_only_${System.currentTimeMillis()}.mp4")
            // copy the video as it is, replace the audio
            ffmpeg("-y -i ${input.path} -i ${wavVocals.path} -map 0:v:0 -map 1:a:0 -c:v copy -c:a aac -b:a 192k -shortest ${out.path}")
            out
        } else {
            val out = File(outDir, "vocals_only_${System.currentTimeMillis()}.m4a")
            ffmpeg("-y -i ${wavVocals.path} -c:a aac -b:a 192k ${out.path}")
            out
        }.also { onProgress(100, "Done") }
    }

    private fun ffmpeg(cmd: String) {
        val session = FFmpegKit.execute(cmd)
        if (!ReturnCode.isSuccess(session.returnCode)) {
            throw RuntimeException("FFmpeg failed: ${session.failStackTrace ?: session.output.takeLast(300)}")
        }
    }
}
