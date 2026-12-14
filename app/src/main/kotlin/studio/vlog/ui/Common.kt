package studio.vlog.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.swing.JFileChooser
import javax.swing.filechooser.FileNameExtensionFilter
import org.jetbrains.skia.Image as SkImage

val Sun = Color(0xFFFFCD4D)
val Ink = Color(0xFF1E1810)

fun decode(bytes: ByteArray): ImageBitmap? = runCatching { SkImage.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull()

@Composable
fun FileImage(file: File?, modifier: Modifier = Modifier, revision: Int = 0, crop: Boolean = true) {
    val bmp by produceState<ImageBitmap?>(null, file?.path, revision, file?.lastModified()) {
        value = file?.takeIf { it.exists() }?.let { f -> withContext(Dispatchers.IO) { decode(f.readBytes()) } }
    }
    ImageOrPlaceholder(bmp, modifier, crop)
}

@Composable
fun ImageOrPlaceholder(bmp: ImageBitmap?, modifier: Modifier, crop: Boolean = true) {
    if (bmp != null) Image(bmp, null, modifier, contentScale = if (crop) ContentScale.Crop else ContentScale.Fit)
    else Box(modifier.background(Color(0xFF2A2A2A)))
}

@Composable
fun SectionTitle(text: String, sub: String? = null) {
    Column(Modifier.padding(bottom = 12.dp)) {
        Text(text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        sub?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp) }
    }
}

/** Text field that edits a Double; keeps the typed text until it parses. */
@Composable
fun NumberField(label: String, value: Double, modifier: Modifier = Modifier.width(110.dp), onChange: (Double) -> Unit) {
    var text by remember(value) { mutableStateOf(fmt(value)) }
    OutlinedTextField(text, { t -> text = t; t.replace(',', '.').toDoubleOrNull()?.let(onChange) },
        label = { Text(label) }, singleLine = true, modifier = modifier)
}

fun fmt(x: Double): String = if (x == Math.floor(x)) x.toLong().toString() else "%.2f".format(java.util.Locale.ROOT, x)

fun mmss(sec: Double): String = "%d:%02d".format(sec.toInt() / 60, sec.toInt() % 60)

fun chooseFolder(title: String): File? {
    val fc = JFileChooser().apply { fileSelectionMode = JFileChooser.DIRECTORIES_ONLY; dialogTitle = title }
    return if (fc.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) fc.selectedFile else null
}

fun chooseFile(title: String, vararg ext: String): File? {
    val fc = JFileChooser().apply {
        dialogTitle = title
        if (ext.isNotEmpty()) fileFilter = FileNameExtensionFilter(ext.joinToString(", "), *ext)
    }
    return if (fc.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) fc.selectedFile else null
}

fun openInExplorer(file: File) {
    runCatching {
        if (studio.vlog.engine.Ffmpeg.isWindows && file.isFile) ProcessBuilder("explorer.exe", "/select,", file.path).start()
        else java.awt.Desktop.getDesktop().open(if (file.isDirectory) file else file.parentFile)
    }
}

@Composable
fun Hint(text: String) = Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
