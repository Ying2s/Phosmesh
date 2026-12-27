package com.dian.devicecheck

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.provider.MediaStore
import java.io.ByteArrayOutputStream
import java.io.File

private const val PICKER_THUMBNAIL_ID = "com.android.providers.media.module:id/icon_thumbnail"
private const val PHOTO_SIDE = 32
private const val JPEG_QUALITY = 90
private const val JPEG_SOI_BYTES = 2
private const val PICKER_TIMEOUT_MS = 15_000L

internal class GalleryImportChecks(
    private val ui: UiDriver,
    private val facts: FixtureFacts,
    private val context: Context,
) {
    fun run() {
        val imageDir = File(facts.root, "assets/images")
        val before = imageDir.list().orEmpty().toSet()
        val resolver = context.contentResolver
        val displayName = "${facts.root.name}-gallery.jpg"
        val values =
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/PhosmeshAcceptance")
                put(MediaStore.Images.Media.DATE_TAKEN, System.currentTimeMillis())
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        val uri =
            checkNotNull(
                resolver.insert(
                    MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                    values,
                )
            ) {
                "Could not add the acceptance photo"
            }
        try {
            checkNotNull(resolver.openOutputStream(uri)).use {
                it.write(photoWithOutOfBoundsExifOffset())
            }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            check(resolver.update(uri, values, null, null) == 1)
            openAndPickPhoto()
            ui.awaitText("图片已写入受控目录并插入正文", PICKER_TIMEOUT_MS)
            val media = (imageDir.list().orEmpty().toSet() - before).single()
            verifyPhotoSaved(File(imageDir, media))
            ui.click("返回画布")
        } finally {
            resolver.delete(uri, null, null)
        }
    }

    private fun openAndPickPhoto() {
        ui.click("RootShared")
        ui.click("编辑")
        ui.awaitText(DETAIL_BACK)
        ui.scrollTo("相册", scrollClass = "android.widget.HorizontalScrollView")
        ui.click("相册")
        ui.clickResource(PICKER_THUMBNAIL_ID)
    }

    private fun verifyPhotoSaved(image: File) {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(image.absolutePath, options)
        check(options.outWidth == PHOTO_SIDE && options.outHeight == PHOTO_SIDE)
        val node =
            facts.nodes(facts.canvas("DeviceMindmap")).first {
                facts.note(it.getString("module")).readText().contains("title: RootShared")
            }
        val note = facts.note(node.getString("module"))
        val mediaPath = "assets/images/${image.name}"
        awaitCondition("gallery image link persisted in the note") {
            note.readText().contains(mediaPath) && facts.quiet()
        }
    }
}

private fun photoWithOutOfBoundsExifOffset(): ByteArray {
    val image = Bitmap.createBitmap(PHOTO_SIDE, PHOTO_SIDE, Bitmap.Config.ARGB_8888)
    val output = ByteArrayOutputStream()
    try {
        check(image.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output))
    } finally {
        image.recycle()
    }
    val jpeg = output.toByteArray()
    // APP1 Exif header with a little-endian IFD offset of Int.MAX_VALUE.
    val exif = java.util.HexFormat.of().parseHex("ffe1001045786966000049492a00ffffff7f")
    return jpeg.copyOfRange(0, JPEG_SOI_BYTES) + exif + jpeg.copyOfRange(JPEG_SOI_BYTES, jpeg.size)
}
