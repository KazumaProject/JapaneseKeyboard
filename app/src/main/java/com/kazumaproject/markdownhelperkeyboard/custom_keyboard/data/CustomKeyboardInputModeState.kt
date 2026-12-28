package com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey

/**
 * カスタムキーボードごとの直近トグル入力モードを保持するエンティティ。
 *
 * レイアウト本体 ([CustomKeyboardLayout]) と 1:0..1 で紐づき、
 * 親レイアウト削除時は FOREIGN KEY の ON DELETE CASCADE により自動削除される。
 * ユーザーが SwitchRomajiEnglish / SwitchDirectMode を明示的に操作した項目だけ
 * non-null で保存され、レイアウト編集保存時は同一トランザクションでリセットされる。
 */
@Entity(
    tableName = "custom_keyboard_input_modes",
    foreignKeys = [
        ForeignKey(
            entity = CustomKeyboardLayout::class,
            parentColumns = ["layoutId"],
            childColumns = ["ownerLayoutId"],
            onDelete = ForeignKey.CASCADE
        )
    ]
)
data class CustomKeyboardInputModeState(
    @PrimaryKey
    val ownerLayoutId: Long,
    val lastRomajiMode: Boolean? = null,
    val lastDirectMode: Boolean? = null
)

/**
 * レイアウトメタデータと永続化された直近トグル入力モードのトランザクション一貫スナップショット。
 */
data class CustomKeyboardLayoutWithInputMode(
    @Embedded val layout: CustomKeyboardLayout,
    val savedRomajiMode: Boolean? = null,
    val savedDirectMode: Boolean? = null
)
