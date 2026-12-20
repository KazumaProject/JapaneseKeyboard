package com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior

import com.kazumaproject.markdownhelperkeyboard.ime_service.state.InputTypeForIME
import org.junit.Assert.assertEquals
import org.junit.Test

class PasswordInputComposingPolicyTest {

    @Test
    fun textPasswordTypesUseComposingWhenCandidatesHiddenAndComposeEnabled() {
        val textPasswords = listOf(
            InputTypeForIME.TextPassword,
            InputTypeForIME.TextWebPassword,
            InputTypeForIME.TextVisiblePassword,
        )
        textPasswords.forEach { type ->
            assertEquals(
                type.toString(),
                PasswordCharInputMode.COMPOSING_EDITABLE,
                PasswordInputComposingPolicy.resolveCharInputMode(
                    inputType = type,
                    hideCandidatesInPassword = true,
                    allowComposingWhenCandidatesHidden = true,
                ),
            )
        }
    }

    @Test
    fun textPasswordTypesUseDirectCommitWhenCandidatesHiddenAndComposeDisabled() {
        val textPasswords = listOf(
            InputTypeForIME.TextPassword,
            InputTypeForIME.TextWebPassword,
            InputTypeForIME.TextVisiblePassword,
        )
        textPasswords.forEach { type ->
            assertEquals(
                type.toString(),
                PasswordCharInputMode.DIRECT_COMMIT,
                PasswordInputComposingPolicy.resolveCharInputMode(
                    inputType = type,
                    hideCandidatesInPassword = true,
                    allowComposingWhenCandidatesHidden = false,
                ),
            )
        }
    }

    @Test
    fun numberPasswordRemainsDirectCommitWheneverCandidatesAreHidden() {
        assertEquals(
            PasswordCharInputMode.DIRECT_COMMIT,
            PasswordInputComposingPolicy.resolveCharInputMode(
                inputType = InputTypeForIME.NumberPassword,
                hideCandidatesInPassword = true,
                allowComposingWhenCandidatesHidden = true,
            ),
        )
        assertEquals(
            PasswordCharInputMode.DIRECT_COMMIT,
            PasswordInputComposingPolicy.resolveCharInputMode(
                inputType = InputTypeForIME.NumberPassword,
                hideCandidatesInPassword = true,
                allowComposingWhenCandidatesHidden = false,
            ),
        )
    }

    @Test
    fun passwordFieldsAlwaysAllowComposingWhenCandidatesAreShown() {
        val allPasswords = listOf(
            InputTypeForIME.TextPassword,
            InputTypeForIME.TextWebPassword,
            InputTypeForIME.TextVisiblePassword,
            InputTypeForIME.NumberPassword,
        )
        for (type in allPasswords) {
            for (allowCompose in listOf(false, true)) {
                assertEquals(
                    "$type allowCompose=$allowCompose",
                    PasswordCharInputMode.COMPOSING_EDITABLE,
                    PasswordInputComposingPolicy.resolveCharInputMode(
                        inputType = type,
                        hideCandidatesInPassword = false,
                        allowComposingWhenCandidatesHidden = allowCompose,
                    ),
                )
            }
        }
    }

    @Test
    fun nonPasswordTypesAlwaysReturnComposingEditable() {
        val nonPasswords = listOf(
            InputTypeForIME.Text,
            InputTypeForIME.TextEmailAddress,
            InputTypeForIME.TextUri,
            InputTypeForIME.Number,
            InputTypeForIME.TypeNull,
        )
        for (type in nonPasswords) {
            assertEquals(
                type.toString(),
                PasswordCharInputMode.COMPOSING_EDITABLE,
                PasswordInputComposingPolicy.resolveCharInputMode(
                    inputType = type,
                    hideCandidatesInPassword = true,
                    allowComposingWhenCandidatesHidden = false,
                ),
            )
        }
    }
}
