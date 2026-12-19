package com.kazumaproject.core.ui.skin

import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.key_window.KeyWindowLayout

/** The selected label changes immediately. Only its surrounding cell animates. */
internal object NaturePopupMotion {
    private val bloom = OvershootInterpolator(1.2f)
    private val firefly = DecelerateInterpolator(1.5f)
    private val gummy = OvershootInterpolator(2.4f)

    fun show(view: View, id: KeyboardSkinId) {
        clear(view)
        view.scaleX = .82f
        view.scaleY = if (id == KeyboardSkinId.RAMUNE_GUMMY) .65f else .82f
        settle(view, id, 1f)
    }

    fun openCell(cell: KeyWindowLayout, id: KeyboardSkinId) {
        clear(cell)
        if (id == KeyboardSkinId.SUMIRE_BLOOM) {
            // Keep labels apart even when the user flicks before the first frame settles.
            cell.translationX = (cell.width - cell.left) * .24f
            cell.translationY = (cell.height - cell.top) * .24f
        }
        cell.scaleX = .8f
        cell.scaleY = if (id == KeyboardSkinId.RAMUNE_GUMMY) .7f else .8f
        selectCell(cell, id)
    }

    fun selectCell(cell: KeyWindowLayout, id: KeyboardSkinId) {
        val scale = when {
            cell.skinSelected -> 1f
            id == KeyboardSkinId.FIREFLY_NIGHT -> .83f
            else -> .91f
        }
        cell.animate().cancel()
        cell.animate().translationX(0f).translationY(0f)
        settle(cell, id, scale)
    }

    private fun settle(view: View, id: KeyboardSkinId, target: Float) {
        val curve = when (id) {
            KeyboardSkinId.SUMIRE_BLOOM -> bloom
            KeyboardSkinId.FIREFLY_NIGHT -> firefly
            else -> gummy
        }
        view.animate().scaleX(target).scaleY(target)
            .setDuration(if (id == KeyboardSkinId.RAMUNE_GUMMY) 155L else 120L)
            .setInterpolator(curve)
            .start()
    }

    fun clear(view: View) {
        view.animate().cancel()
        view.alpha = 1f
        view.scaleX = 1f
        view.scaleY = 1f
        if (view is KeyWindowLayout && view.skinGuide) {
            view.translationX = 0f
            view.translationY = 0f
        }
    }
}
