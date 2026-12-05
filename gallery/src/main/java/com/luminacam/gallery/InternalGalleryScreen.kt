package com.luminacam.gallery

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.RectF
import android.media.MediaPlayer
import android.net.Uri
import android.provider.MediaStore
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.MotionPhotosOn
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.luminacam.camera.MotionPhotoMuxer
import com.luminacam.processing.MediaStorePhotoSaver
import com.luminacam.ui.liquidGlass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream

data class GalleryMediaItem(
    val uri: Uri,
    val displayName: String,
    val dateAddedSec: Long,
    val isVideo: Boolean
)

@Composable
fun InternalGalleryScreen(
    cropEditor: SuperResCropEditor,
    onCloseGallery: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var mediaItems by remember { mutableStateOf<List<GalleryMediaItem>>(emptyList()) }
    var selectedItem by remember { mutableStateOf<GalleryMediaItem?>(null) }
    var isEditingCrop by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        mediaItems = loadLuminaCamMedia(context)
        selectedItem = mediaItems.firstOrNull()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .systemBarsPadding()
    ) {
        val current = selectedItem
        if (current != null && !current.isVideo && isEditingCrop) {
            CropAndSuperResEditorView(
                uri = current.uri,
                cropEditor = cropEditor,
                onSaved = {
                    isEditingCrop = false
                    scope.launch {
                        mediaItems = loadLuminaCamMedia(context)
                        selectedItem = mediaItems.firstOrNull()
                    }
                },
                onCancel = { isEditingCrop = false }
            )
        } else {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp)
                        .liquidGlass()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onCloseGallery) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Kembali ke Kamera", tint = Color.White)
                    }
                    Text(
                        text = current?.displayName ?: "Galeri LuminaCam",
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (current != null && !current.isVideo) {
                        IconButton(onClick = { isEditingCrop = true }) {
                            Icon(Icons.Rounded.Crop, contentDescription = "Crop Super-Resolution", tint = Color(0xFFFACC15))
                        }
                    } else {
                        Spacer(Modifier.width(48.dp))
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    if (current == null) {
                        Text("Belum ada foto atau video hasil pemrosesan.", color = Color.White.copy(alpha = 0.6f))
                    } else if (current.isVideo) {
                        VideoPlaybackViewer(uri = current.uri)
                    } else {
                        MotionPhotoInteractiveViewer(uri = current.uri)
                    }
                }

                LazyVerticalGrid(
                    columns = GridCells.Fixed(4),
                    modifier = Modifier
                        .height(140.dp)
                        .fillMaxWidth()
                        .padding(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(mediaItems, key = { it.uri }) { item ->
                        GalleryThumbnailTile(
                            item = item,
                            isSelected = item.uri == current?.uri,
                            onClick = { selectedItem = item }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoPlaybackViewer(uri: Uri) {
    AndroidView(
        factory = { ctx ->
            VideoView(ctx).apply {
                setVideoURI(uri)
                setOnPreparedListener { mp ->
                    mp.isLooping = true
                    start()
                }
            }
        },
        update = { view ->
            view.setVideoURI(uri)
            view.start()
        },
        modifier = Modifier.fillMaxSize()
    )
}

@Composable
private fun MotionPhotoInteractiveViewer(uri: Uri) {
    val context = LocalContext.current
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var embeddedVideoInfo by remember { mutableStateOf<Pair<File, Pair<Long, Long>>?>(null) }
    var isHoldingToPlay by remember { mutableStateOf(false) }

    LaunchedEffect(uri) {
        isHoldingToPlay = false
        withContext(Dispatchers.IO) {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                bitmap = BitmapFactory.decodeStream(stream)
            }
            val tempCheck = File(context.cacheDir, "inspect_${uri.lastPathSegment}.jpg")
            context.contentResolver.openInputStream(uri)?.use { input ->
                tempCheck.outputStream().use { out -> input.copyTo(out) }
            }
            val offsetInfo = MotionPhotoMuxer.extractEmbeddedVideoOffset(tempCheck)
            embeddedVideoInfo = if (offsetInfo != null) tempCheck to offsetInfo else null
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(embeddedVideoInfo) {
                detectTapGestures(
                    onPress = {
                        if (embeddedVideoInfo != null) {
                            isHoldingToPlay = true
                            tryAwaitRelease()
                            isHoldingToPlay = false
                        }
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        if (isHoldingToPlay && embeddedVideoInfo != null) {
            val (file, offsetAndLen) = embeddedVideoInfo!!
            AndroidView(
                factory = { ctx ->
                    SurfaceView(ctx).apply {
                        holder.addCallback(object : SurfaceHolder.Callback {
                            var player: MediaPlayer? = null
                            override fun surfaceCreated(holder: SurfaceHolder) {
                                runCatching {
                                    player = MediaPlayer().apply {
                                        setDisplay(holder)
                                        FileInputStream(file).use { fis ->
                                            setDataSource(fis.fd, offsetAndLen.first, offsetAndLen.second)
                                        }
                                        isLooping = true
                                        prepare()
                                        start()
                                    }
                                }
                            }
                            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, ht: Int) = Unit
                            override fun surfaceDestroyed(h: SurfaceHolder) {
                                runCatching { player?.stop(); player?.release() }
                            }
                        })
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
        } else {
            bitmap?.let { bmp ->
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "Foto Galeri",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        if (embeddedVideoInfo != null && !isHoldingToPlay) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(16.dp)
                    .liquidGlass()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(Icons.Rounded.MotionPhotosOn, contentDescription = null, tint = Color(0xFFFACC15), modifier = Modifier.size(16.dp))
                Text("Tekan & Tahan untuk Foto Live", color = Color.White, fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun CropAndSuperResEditorView(
    uri: Uri,
    cropEditor: SuperResCropEditor,
    onSaved: () -> Unit,
    onCancel: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var sourceBmp by remember { mutableStateOf<Bitmap?>(null) }
    var selectedPreset by remember { mutableStateOf(CropAspectPreset.FREE) }
    var rotationDeg by remember { mutableFloatStateOf(0f) }
    var isSaving by remember { mutableStateOf(false) }

    LaunchedEffect(uri) {
        withContext(Dispatchers.IO) {
            context.contentResolver.openInputStream(uri)?.use {
                sourceBmp = BitmapFactory.decodeStream(it)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = onCancel) { Text("Batal", color = Color.White) }
            Text("Editor Crop Super-Resolution", color = Color.White, fontWeight = FontWeight.Bold)
            TextButton(
                enabled = !isSaving && sourceBmp != null,
                onClick = {
                    val bmp = sourceBmp ?: return@TextButton
                    isSaving = true
                    scope.launch(Dispatchers.Default) {
                        val rect = when (selectedPreset) {
                            CropAspectPreset.SQUARE -> RectF(0.15f, 0.2f, 0.85f, 0.8f)
                            CropAspectPreset.SIXTEEN_NINE -> RectF(0.05f, 0.28f, 0.95f, 0.72f)
                            CropAspectPreset.NINE_SIXTEEN -> RectF(0.28f, 0.05f, 0.72f, 0.95f)
                            else -> RectF(0.1f, 0.1f, 0.9f, 0.9f)
                        }
                        val enhanced = cropEditor.applyCropAndSuperRes(bmp, rect, rotationDeg)
                        MediaStorePhotoSaver.saveProcessedPhoto(
                            context = context,
                            bitmap = enhanced,
                            preferHeic = false,
                            motionPhotoBytes = null,
                            iso = 100,
                            exposureTimeNs = 10_000_000L,
                            focalLengthMm = 24f
                        )
                        withContext(Dispatchers.Main) {
                            isSaving = false
                            onSaved()
                        }
                    }
                }
            ) {
                Text(if (isSaving) "Memproses SR..." else "Simpan HD", color = Color(0xFFFACC15), fontWeight = FontWeight.Bold)
            }
        }

        sourceBmp?.let { bmp ->
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "Pratinjau Crop",
                contentScale = ContentScale.Fit,
                modifier = Modifier.weight(1f)
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CropAspectPreset.entries.forEach { preset ->
                    FilterChip(
                        selected = selectedPreset == preset,
                        onClick = { selectedPreset = preset },
                        label = { Text(preset.label) }
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Rotasi ${rotationDeg.toInt()}°", color = Color.White, fontSize = 12.sp)
                Slider(
                    value = rotationDeg,
                    onValueChange = { rotationDeg = it },
                    valueRange = -45f..45f,
                    modifier = Modifier.padding(start = 12.dp)
                )
            }
        }
    }
}

@Composable
private fun GalleryThumbnailTile(
    item: GalleryMediaItem,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    var thumb by remember { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(item.uri) {
        withContext(Dispatchers.IO) {
            if (!item.isVideo) {
                val opts = BitmapFactory.Options().apply { inSampleSize = 8 }
                context.contentResolver.openInputStream(item.uri)?.use {
                    thumb = BitmapFactory.decodeStream(it, null, opts)
                }
            }
        }
    }

    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .background(if (isSelected) Color(0xFFFACC15) else Color.DarkGray, RoundedCornerShape(8.dp))
            .padding(if (isSelected) 2.dp else 0.dp)
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        if (item.isVideo) {
            Icon(Icons.Rounded.PlayCircle, contentDescription = item.displayName, tint = Color.White, modifier = Modifier.size(32.dp))
        } else {
            thumb?.let {
                Image(
                    bitmap = it.asImageBitmap(),
                    contentDescription = item.displayName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}

private suspend fun loadLuminaCamMedia(context: Context): List<GalleryMediaItem> = withContext(Dispatchers.IO) {
    val result = mutableListOf<GalleryMediaItem>()
    val selection = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
    val selectionArgs = arrayOf("%LuminaCam%")

    context.contentResolver.query(
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
        arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.DATE_ADDED),
        selection,
        selectionArgs,
        null
    )?.use { cursor ->
        val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
        val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
        val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
        while (cursor.moveToNext()) {
            val id = cursor.getLong(idCol)
            val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
            result += GalleryMediaItem(uri, cursor.getString(nameCol), cursor.getLong(dateCol), isVideo = false)
        }
    }

    context.contentResolver.query(
        MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
        arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.DATE_ADDED),
        selection,
        selectionArgs,
        null
    )?.use { cursor ->
        val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
        val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
        val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
        while (cursor.moveToNext()) {
            val id = cursor.getLong(idCol)
            val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
            result += GalleryMediaItem(uri, cursor.getString(nameCol), cursor.getLong(dateCol), isVideo = true)
        }
    }

    result.sortedByDescending { it.dateAddedSec }
}
