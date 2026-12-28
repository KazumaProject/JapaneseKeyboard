package com.kazumaproject.custom_keyboard.data

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache
import android.widget.ImageView
import com.kazumaproject.core.ui.font.KeyboardFontGlyphDrawable
import java.io.File

object KeyIconResolver {
    const val USER_ICON_DIRECTORY = "custom_key_icons"

    private val bitmapCache = object : LruCache<String, android.graphics.Bitmap>(32) {}

    fun hasIcon(keyData: KeyData): Boolean =
        (keyData.keyType == KeyType.MIXED_FLICK || keyData.isSpecialKey) &&
            (hasIconOverride(keyData) ||
                (keyData.drawableResId != null && !suppressesDoNothingDefaultContent(keyData)))

    fun withMixedFlickTapIcon(keyData: KeyData, layout: KeyboardLayout?): KeyData {
        if (keyData.keyType != KeyType.MIXED_FLICK) return keyData
        val tap = layout?.flickKeyMaps?.get(keyData.keyId ?: keyData.label)
            ?.firstOrNull()?.get(FlickDirection.TAP)
        val icon = (tap as? FlickAction.Action)?.icon?.takeIf {
            it.type == KeyIconType.DRAWABLE_RESOURCE_NAME && KeyIconBuiltInDrawable.isAllowed(it.value)
        }
        val tapAction = when (tap) {
            is FlickAction.Action -> tap.action
            is FlickAction.Input -> null
            null -> keyData.action
        }
        val defaultIcon = KeyActionMapper.iconResIdForAction(tapAction)
            .takeIf { keyData.label.isEmpty() }
        return keyData.copy(icon = icon ?: keyData.icon, drawableResId = defaultIcon)
    }

    fun hasIconOverride(keyData: KeyData): Boolean =
        keyData.icon?.isOverride() == true

    fun resolvedLabelForRendering(keyData: KeyData, context: Context? = null): String {
        if (suppressesDoNothingDefaultContent(keyData)) return ""
        if (keyData.keyType != KeyType.MIXED_FLICK || keyData.label.isNotEmpty()) return keyData.label

        return when (val action = keyData.action) {
            is KeyAction.Text -> action.text
            is KeyAction.InputText -> action.text
            null -> ""
            else -> context?.let {
                KeyActionMapper.getDisplayActions(it).firstOrNull { option ->
                    option.action::class == action::class
                }?.displayName
            } ?: KeyActionMapper.fromKeyAction(action).orEmpty()
        }
    }

    fun contentDescriptionForKey(keyData: KeyData, context: Context? = null): String {
        val action = keyData.action
        if (action is KeyAction.VoiceInput) {
            return context?.let { KeyActionMapper.displayNameForAction(it, action) }
                ?: KeyActionMapper.fromKeyAction(action).orEmpty()
        }
        return resolvedLabelForRendering(keyData, context)
    }

    fun shouldTintIcon(icon: KeyIconRef?, fallbackResId: Int?): Boolean {
        return when (icon?.type) {
            KeyIconType.USER_IMAGE_FILE -> false
            KeyIconType.DRAWABLE_RESOURCE_NAME -> true
            KeyIconType.ACTION_DEFAULT,
            null -> fallbackResId != null
        }
    }

    fun shouldTintIcon(keyData: KeyData): Boolean =
        !suppressesDoNothingDefaultContent(keyData) &&
                shouldTintIcon(keyData.icon, keyData.drawableResId)

    fun setImage(imageView: ImageView, keyData: KeyData) {
        val fallbackResId = keyData.drawableResId
            .takeUnless { suppressesDoNothingDefaultContent(keyData) }
        val drawable = resolveDrawable(imageView.context, keyData.icon, fallbackResId)
        if (drawable != null) {
            imageView.setImageDrawable(drawable)
        } else {
            imageView.setImageDrawable(null)
        }
    }

    fun resolveDrawable(context: Context, icon: KeyIconRef?, fallbackResId: Int?): Drawable? {
        val overrideDrawable = when (icon?.type) {
            KeyIconType.DRAWABLE_RESOURCE_NAME ->
                KeyIconBuiltInDrawable.resolve(icon.value)
                    ?.let { KeyboardFontGlyphDrawable.create(context, it) }

            KeyIconType.USER_IMAGE_FILE ->
                icon.value?.let { loadUserImageDrawable(context, it) }

            KeyIconType.ACTION_DEFAULT,
            null -> null
        }
        if (overrideDrawable != null) return overrideDrawable
        return fallbackResId?.let { KeyboardFontGlyphDrawable.create(context, it) }
    }

    private fun suppressesDoNothingDefaultContent(keyData: KeyData): Boolean =
        keyData.isSpecialKey &&
                keyData.action == KeyAction.DoNothing &&
                !hasIconOverride(keyData)

    private fun loadUserImageDrawable(context: Context, relativePath: String): Drawable? {
        val safePath = relativePath
            .takeIf { it.startsWith("$USER_ICON_DIRECTORY/") }
            ?.takeIf { !it.contains("..") }
            ?: return null
        val file = File(context.filesDir, safePath)
        if (!file.isFile) return null
        val key = file.absolutePath + ":" + file.lastModified()
        val bitmap = bitmapCache.get(key) ?: BitmapFactory.decodeFile(file.absolutePath)
            ?.also { bitmapCache.put(key, it) }
            ?: return null
        return BitmapDrawable(context.resources, bitmap)
    }
}
