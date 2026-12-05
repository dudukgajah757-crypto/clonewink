package app.klonwink

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas as DrawCanvas
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.sp
import android.graphics.drawable.ColorDrawable
import java.io.File
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Token warna (placeholder netral; diganti saat tahap brand)
object T {
    val bg = Color(0xFF111418)
    val surface = Color(0xFF1B2027)
    val text = Color(0xFFE8EAED)
    val muted = Color(0xFF9AA0A6)
    val accent = Color(0xFF4DB6AC)
    val onAccent = Color(0xFF00201D)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setBackgroundDrawable(ColorDrawable(0xFF111418.toInt()))
        // Catat error ke file, lalu tampilkan di layar saat app dibuka lagi
        val crashFile = File(filesDir, "crash.txt")
        val lastCrash = if (crashFile.exists()) crashFile.readText() else null
        Thread.setDefaultUncaughtExceptionHandler { _, e ->
            crashFile.writeText(android.util.Log.getStackTraceString(e))
            android.os.Process.killProcess(android.os.Process.myPid())
        }
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = T.accent, onPrimary = T.onAccent,
                    background = T.bg, surface = T.surface, onSurface = T.text
                )
            ) {
                if (lastCrash != null) CrashView(lastCrash) { crashFile.delete(); recreate() }
                else Screen()
            }
        }
    }
}

@Composable
fun CrashView(text: String, onRetry: () -> Unit) {
    Column(
        Modifier.fillMaxSize().background(T.bg).statusBarsPadding().navigationBarsPadding()
            .padding(16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("App berhenti karena error. Screenshot layar ini dan kirim ke Claude.", color = T.text)
        Button(onClick = onRetry) { Text("Hapus catatan dan coba lagi") }
        Text(text.take(3000), color = T.muted, fontSize = 11.sp)
    }
}

@Composable
fun Screen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var before by remember { mutableStateOf<Bitmap?>(null) }
    var after by remember { mutableStateOf<Bitmap?>(null) }
    var strength by remember { mutableFloatStateOf(0.6f) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Pilih satu foto untuk dipertajam dan diperbesar.") }

    fun run(src: Bitmap, s: Float) {
        scope.launch {
            busy = true
            status = "Memproses..."
            after = withContext(Dispatchers.Default) { enhance(src, s) }
            busy = false
            status = "Selesai. Geser gambar untuk membandingkan."
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            val bmp = withContext(Dispatchers.IO) { decode(ctx, uri) }
            if (bmp == null) { status = "Foto tidak bisa dibuka."; return@launch }
            before = bmp
            after = null
            run(bmp, strength)
        }
    }

    Column(
        Modifier.fillMaxSize().background(T.bg).statusBarsPadding().navigationBarsPadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("KlonWink", color = T.text, style = MaterialTheme.typography.titleLarge)
        Button(onClick = {
            picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }, enabled = !busy) { Text("Pilih foto") }

        val b = before
        val a = after
        if (b != null && a != null) Compare(b, a)

        if (b != null) {
            Text("Kekuatan penajaman", color = T.muted)
            Slider(
                value = strength,
                onValueChange = { strength = it },
                onValueChangeFinished = { run(b, strength) },
                enabled = !busy
            )
        }
        if (a != null) {
            Button(onClick = {
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { save(ctx, a) }
                    status = if (ok) "Tersimpan di Pictures/KlonWink." else "Gagal menyimpan."
                }
            }, enabled = !busy) { Text("Simpan ke galeri") }
        }
        Text(status, color = T.muted)
    }
}

@Composable
fun Compare(before: Bitmap, after: Bitmap) {
    var frac by remember { mutableFloatStateOf(0.5f) }
    val ratio = before.width.toFloat() / before.height
    Box(
        Modifier.fillMaxWidth().aspectRatio(ratio).pointerInput(Unit) {
            detectHorizontalDragGestures { change, _ ->
                frac = (change.position.x / size.width).coerceIn(0f, 1f)
            }
        }
    ) {
        DrawCanvas(Modifier.fillMaxSize()) {
            val dst = IntSize(size.width.toInt(), size.height.toInt())
            drawImage(after.asImageBitmap(), dstSize = dst)
            val x = size.width * frac
            androidx.compose.ui.graphics.drawscope.clipRect(right = x) {
                drawImage(before.asImageBitmap(), dstSize = dst)
            }
            drawLine(Color.White, Offset(x, 0f), Offset(x, size.height), strokeWidth = 4f)
        }
    }
}

// Decode dengan batas sisi terpanjang 2048 px supaya memori aman
fun decode(ctx: Context, uri: Uri): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    var s = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / s > 2048) s *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = s }
    return ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
}

// Versi awal tanpa model AI: perbesar 2x (maks sisi 3072) lalu pertajam (unsharp 3x3)
fun enhance(src: Bitmap, strength: Float): Bitmap {
    val scale = minOf(2f, 3072f / maxOf(src.width, src.height)).coerceAtLeast(1f)
    val w = (src.width * scale).toInt()
    val h = (src.height * scale).toInt()
    val up = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    Canvas(up).drawBitmap(src, null, Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
    return sharpen(up, strength * 1.5f)
}

fun sharpen(bmp: Bitmap, amount: Float): Bitmap {
    val w = bmp.width
    val h = bmp.height
    val px = IntArray(w * h)
    bmp.getPixels(px, 0, w, 0, 0, w, h)
    val out = IntArray(w * h)
    for (y in 0 until h) {
        for (x in 0 until w) {
            var r = 0; var g = 0; var b = 0
            for (dy in -1..1) for (dx in -1..1) {
                val p = px[(y + dy).coerceIn(0, h - 1) * w + (x + dx).coerceIn(0, w - 1)]
                r += (p shr 16) and 255; g += (p shr 8) and 255; b += p and 255
            }
            val c = px[y * w + x]
            val cr = (c shr 16) and 255
            val cg = (c shr 8) and 255
            val cb = c and 255
            val nr = (cr + amount * (cr - r / 9f)).toInt().coerceIn(0, 255)
            val ng = (cg + amount * (cg - g / 9f)).toInt().coerceIn(0, 255)
            val nb = (cb + amount * (cb - b / 9f)).toInt().coerceIn(0, 255)
            out[y * w + x] = (255 shl 24) or (nr shl 16) or (ng shl 8) or nb
        }
    }
    val res = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    res.setPixels(out, 0, w, 0, 0, w, h)
    return res
}

fun save(ctx: Context, bmp: Bitmap): Boolean {
    val v = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "klonwink_${System.currentTimeMillis()}.jpg")
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/KlonWink")
    }
    val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: return false
    return ctx.contentResolver.openOutputStream(uri)?.use {
        bmp.compress(Bitmap.CompressFormat.JPEG, 95, it)
    } ?: false
}
