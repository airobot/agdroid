package dev.agdroid.ui

import android.content.ClipData
import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.agdroid.R
import dev.agdroid.core.PasteReply
import dev.agdroid.core.PastedImage
import dev.agdroid.core.ShellEscape
import dev.agdroid.core.UiText
import dev.agdroid.ssh.PaneController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/** Что вставить: текст важнее картинки рядом с ним, как на маке. */
internal sealed interface Clip {
    class Text(val text: String) : Clip
    class Image(val uri: Uri, val type: String) : Clip

    companion object {
        fun of(clip: ClipData?, context: Context): Clip? {
            val items = (0 until (clip ?: return null).itemCount).map(clip::getItemAt)
            items.firstNotNullOfOrNull { i -> i.text?.toString()?.takeIf { it.isNotEmpty() } }?.let { return Text(it) }
            items.firstNotNullOfOrNull { i -> i.uri?.let { uri -> imageType(uri, clip, context.contentResolver)?.let { Image(uri, it) } } }?.let { return it }
            return items.firstOrNull()?.coerceToText(context)?.toString()?.takeIf { it.isNotEmpty() }?.let(::Text)
        }

        private fun imageType(uri: Uri, clip: ClipData, resolver: ContentResolver): String? {
            if (uri.scheme != ContentResolver.SCHEME_CONTENT) return null
            val told = runCatching { resolver.getType(uri) }.getOrNull() ?: clip.description.takeIf { clip.itemCount == 1 && it.mimeTypeCount > 0 }?.getMimeType(0)
            return told?.takeIf { it.startsWith("image/") }
        }
    }
}

/**
 * Картинка из буфера: копия на хост, а у курсора — её путь без Enter (iOS `PaneSession.paste`). Что закрывает ввод,
 * обрывает и копию: путь не печатается туда, где его уже не ждут.
 */
internal class ImagePaste(private val controller: PaneController, private val context: Context, private val scope: CoroutineScope, private val type: (String) -> Unit) {
    var copying by mutableStateOf(false); private set
    var failure by mutableStateOf<UiText?>(null)
    private var job: Job? = null

    fun start(image: Clip.Image) {
        if (copying || !controller.typable) return
        failure = null
        copying = true
        val open = controller.timesClosed
        job = scope.launch {
            val reply = withContext(Dispatchers.IO) { read(image) }?.let { controller.stage(it) } ?: PasteReply.Refused(UiText.of(R.string.paste_unreadable))
            if (!controller.typable || controller.timesClosed != open) return@launch cancel()
            copying = false
            when (reply) {
                is PasteReply.Staged -> type(ShellEscape.path(reply.path))
                is PasteReply.Refused -> failure = reply.reason
            }
        }
    }

    fun cancel() {
        if (!copying) return
        copying = false
        failure = UiText.of(R.string.paste_interrupted)
        job?.cancel()
    }

    private fun read(image: Clip.Image): PastedImage? = try {
        val resolver = context.contentResolver
        when (image.type) {
            "image/png", "image/jpeg" -> resolver.openInputStream(image.uri)?.use { s ->
                val out = ByteArrayOutputStream()
                val piece = ByteArray(64 * 1024)
                while (out.size() <= PastedImage.MAX_BYTES) { val n = s.read(piece); if (n < 0) break; out.write(piece, 0, n) }
                out.toByteArray()
            }?.takeIf { it.isNotEmpty() }?.let { PastedImage(it, isPng = image.type == "image/png") }
            else -> {
                val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, image.uri)) { d, _, _ -> d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE }
                val out = ByteArrayOutputStream()
                if (bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)) PastedImage(out.toByteArray(), isPng = false) else null
            }
        }
    } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
}
