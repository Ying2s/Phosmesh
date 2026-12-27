package com.dian.app

import android.content.Context
import androidx.core.content.edit

private const val PALETTE_PREFS_NAME = "color_picker_prefs"
private const val ACTIVE_PALETTE_KEY = "active_palette_id"

internal data class MasterPalette(
    val id: String,
    val label: String,
    val swatches: List<String>,
    val previewIndices: List<Int>,
) {
    val previewSwatches: List<String>
        get() = previewIndices.map { swatches[it] }
}

internal object MasterPalettes {
    val all: List<MasterPalette> =
        listOf(
            MasterPalette(
                id = "corbusier",
                label = "柯布西耶建筑矿物色板",
                swatches =
                    listOf(
                        "#1F6A50",
                        "#8BB8A8",
                        "#5F7F96",
                        "#C87D55",
                        "#B85A52",
                        "#D4B46A",
                        "#9AA5A0",
                        "#363D3A",
                    ),
                previewIndices = listOf(0, 1, 2, 3),
            ),
            MasterPalette(
                id = "risograph",
                label = "和纸孔版印刷色板",
                swatches =
                    listOf(
                        "#7FA99B",
                        "#3E6B5C",
                        "#7E97A6",
                        "#C2958B",
                        "#D2B786",
                        "#9B8EA6",
                        "#B5AFA4",
                        "#444C49",
                    ),
                previewIndices = listOf(0, 2, 3, 5),
            ),
            MasterPalette(
                id = "warm_stone",
                label = "暖石极简色板",
                swatches =
                    listOf(
                        "#2B2724",
                        "#5A524C",
                        "#6F7B72",
                        "#9B8F82",
                        "#BFB5A6",
                        "#D8D0C3",
                        "#E6E0D5",
                        "#F4F0E8",
                    ),
                previewIndices = listOf(0, 2, 4, 6),
            ),
            MasterPalette(
                id = "rodchenko",
                label = "罗德琴科构成主义色板",
                swatches =
                    listOf(
                        "#C42B23",
                        "#191919",
                        "#D65A31",
                        "#E2D5B8",
                        "#C99A3B",
                        "#595C5A",
                        "#96968E",
                        "#3D4739",
                    ),
                previewIndices = listOf(0, 1, 3, 7),
            ),
            MasterPalette(
                id = "song_celadon",
                label = "宋代汝窑青釉色板",
                swatches =
                    listOf(
                        "#7FA3A6",
                        "#3A6E62",
                        "#B87A52",
                        "#A85654",
                        "#B2C7BE",
                        "#C9B082",
                        "#DFD9CC",
                        "#323A3B",
                    ),
                previewIndices = listOf(0, 1, 2, 3),
            ),
            MasterPalette(
                id = "oscilloscope",
                label = "荧光示波器色板",
                swatches =
                    listOf(
                        "#2EA878",
                        "#E09A32",
                        "#4FA6B8",
                        "#D95F4B",
                        "#84C9AB",
                        "#232B29",
                        "#566360",
                        "#9EABA7",
                    ),
                previewIndices = listOf(0, 1, 2, 5),
            ),
        )

    fun loadActiveId(context: Context): String {
        val saved =
            context.getSharedPreferences(PALETTE_PREFS_NAME, 0).getString(ACTIVE_PALETTE_KEY, null)
        return all.firstOrNull { it.id == saved }?.id ?: all.first().id
    }

    fun saveActiveId(context: Context, id: String) {
        context.getSharedPreferences(PALETTE_PREFS_NAME, 0).edit {
            putString(ACTIVE_PALETTE_KEY, id)
        }
    }

    fun byId(id: String): MasterPalette = all.firstOrNull { it.id == id } ?: all.first()
}
