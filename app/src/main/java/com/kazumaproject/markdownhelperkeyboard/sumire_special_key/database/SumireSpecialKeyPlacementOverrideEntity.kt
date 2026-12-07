package com.kazumaproject.markdownhelperkeyboard.sumire_special_key.database

import androidx.room.ColumnInfo
import androidx.room.Entity

@Entity(
    tableName = "sumire_special_key_placement_overrides",
    primaryKeys = ["layout_type", "input_mode", "key_id"]
)
data class SumireSpecialKeyPlacementOverrideEntity(
    @ColumnInfo(name = "layout_type") val layoutType: String,
    @ColumnInfo(name = "input_mode") val inputMode: String,
    @ColumnInfo(name = "key_id") val keyId: String,
    @ColumnInfo(name = "row_units") val rowUnits: Int,
    @ColumnInfo(name = "column_units") val columnUnits: Int,
    @ColumnInfo(name = "row_span_units") val rowSpanUnits: Int,
    @ColumnInfo(name = "column_span_units") val columnSpanUnits: Int,
    @ColumnInfo(name = "updated_at") val updatedAt: Long
)


/**
 * A placement override with zero spans marks a special key that another key covers.
 * The key is removed from the layout until the user resets the placement or the area becomes free.
 * [SumireSpecialKeyPlacementOverrideEntity.rowUnits] and [SumireSpecialKeyPlacementOverrideEntity.columnUnits]
 * keep where the key was right before it was hidden, so it can come back there.
 */
val SumireSpecialKeyPlacementOverrideEntity.isHidden: Boolean
    get() = rowSpanUnits == 0 && columnSpanUnits == 0

fun hiddenSumireSpecialKeyPlacement(
    layoutType: String,
    inputMode: String,
    keyId: String,
    updatedAt: Long,
    lastRowUnits: Int = 0,
    lastColumnUnits: Int = 0
): SumireSpecialKeyPlacementOverrideEntity = SumireSpecialKeyPlacementOverrideEntity(
    layoutType = layoutType,
    inputMode = inputMode,
    keyId = keyId,
    rowUnits = lastRowUnits,
    columnUnits = lastColumnUnits,
    rowSpanUnits = 0,
    columnSpanUnits = 0,
    updatedAt = updatedAt
)
