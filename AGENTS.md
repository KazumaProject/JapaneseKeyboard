# IME Engineering Invariants & Verification Guide

This file documents mandatory invariants for modifying `IMEService.kt`, preedit/conversion state,
cursor/selection handling, and keyboard views (`custom_keyboard`, `tenkey`, `qwerty_keyboard`,
`gojuon_keyboard`, `morse_keyboard`). Both human contributors and coding agents must follow these rules.

## 1. Non-Negotiable IME Invariants

1. **Atomic Preedit + Tail Transitions (`PreeditCompositionState`)**
   - `inputString.collect` runs on `Dispatchers.Main.immediate`. Never mutate `stringInTail`,
     `isHenkan`, or `beginHenkan()` *after* updating `_inputString`.
   - Always update `(inputString, stringInTail)` atomically via `preeditState.transition`,
     `preeditState.clear`, `preeditState.extendRight`, `preeditState.shrinkLeft`,
     `preeditState.splitAt`, `preeditState.promoteTail`, or `clearPreeditAndConversionState()`.
   - Keep `inputString` and `stringInTail` strictly disjoint: candidate preview helpers
     (`setSuggestionComposingText`, `displayComposingTextInHardwareKeyboardConnected`,
     `resolvePhysicalCandidateComposition`, `clearPhysicalCandidateCompositionSession`) must never
     mutate `stringInTail`.

2. **Never Erase Composing Text on Enter / Finish**
   - Never call `setComposingText("", 0)` immediately after `finishComposingText()` or inside Enter
     handlers (`finishInputEnterKey`, `handleEmptyInputEnterKey`, `handleEmptyInputEnterKeyFloating`,
     `forceNewLine`, `finishActiveComposingAndClearPreedit`).
   - Always handle `pendingDeferred` (deferred live conversion) and `pendingUnwrittenTail`
     (`pendingTailPromotionAfterCommit && committedText.isEmpty() && tail.isNotEmpty()`) by
     committing `committedText + tail` instead of calling bare `finishComposingText()`.

3. **Long-Text Windowed `ExtractedText` & Orphaned `SPAN_COMPOSING`**
   - Editors such as Google Keep return windowed `ExtractedText` with `startOffset > 0`.
     Never pass raw `extracted.selectionStart` / `extracted.selectionEnd` directly to `setSelection()`.
     Always check `extracted.startOffset >= 0`, guard `extracted.partialStartOffset`, validate bounds
     against `extracted.text`, and add `extracted.startOffset` (or use coordinate-free `commitText`).
   - Preserve orphaned-composing cleanup (`hasAnyActiveEditorComposing()`, `pendingOrphanFinishEcho`)
     in `onUpdateSelection`, `onStartInput`, `onFinishInput`, `onFinishInputView`, and `onWindowHidden`.
   - When committing text with remaining tail or cancelling preedit, preserve delayed IPC echo guards
     (`armStaleCommitSelectionSuppression`, `staleCommitMinPostComposingStart`,
     `preservePreEditOnNextSelectionUpdate`).

4. **All Input Surfaces & Modes Must Stay Consistent**
   - Whenever changing input, conversion, Space, Enter, Delete, or keyboard-switching behavior, verify
     **all applicable surfaces**: TenKey, Sumire, Custom (Flick + Romaji), QWERTY, Gojuon, Morse,
     Floating, Split, Physical keyboard, Number, Symbols, and Password fields.
   - Never recurse from `handleSpaceKeyClickInQWERTY` back into `handleSpaceKeyClick`.
   - In `FlickKeyboardView`, keep multi-touch pointer ID tracking (`cursorPointerId`,
     `lastNonIndependentPointerId`) and initial coordinate seeding on `setCursorMode(true)`.

5. **Async Generation & Revision Guards**
   - Any coroutine or async callback updating candidates, live conversion, Zenz/Nazuna, Gemma
     translation/handwriting, voice recognition, or custom keyboard layout rendering must validate
     its session generation token / `editorMutationRevision` / active input mode before mutating
     UI or composing state.

## 2. Local Verification Commands (Run Before Opening a PR)

### Fast Architectural Contract Tests (~1s once compiled)
Run after **every** edit to `IMEService.kt` or `FlickKeyboardView.kt`:

```bash
./gradlew :app:testFullStandardDebugUnitTest \
  --tests "com.kazumaproject.markdownhelperkeyboard.ime_service.PreeditStateOrderingContractTest" \
  --tests "com.kazumaproject.markdownhelperkeyboard.ime_service.ImeServiceInvariantContractTest" \
  --tests "com.kazumaproject.markdownhelperkeyboard.ime_service.state.PreeditCompositionStateTest"
```

### Core IME Regression Suite (Full + Lite)
Run before opening or updating any PR that touches `IMEService.kt`, `ime_service/**`, or `custom_keyboard/**`:

```bash
./gradlew :app:testFullStandardDebugUnitTest \
  --tests "com.kazumaproject.markdownhelperkeyboard.ime_service.PreeditStateOrderingContractTest" \
  --tests "com.kazumaproject.markdownhelperkeyboard.ime_service.ImeServiceInvariantContractTest" \
  --tests "com.kazumaproject.markdownhelperkeyboard.ime_service.state.PreeditCompositionStateTest" \
  --tests "com.kazumaproject.markdownhelperkeyboard.ime_service.ConversionRangeAndTailStateRegressionTest" \
  --tests "com.kazumaproject.markdownhelperkeyboard.ime_service.LongTextCursorJumpAndOrphanedComposingTest" \
  --tests "com.kazumaproject.markdownhelperkeyboard.ime_service.PhysicalKeyboardCandidateSessionTest" \
  --tests "com.kazumaproject.markdownhelperkeyboard.ime_service.IMEServiceZenzInputTest" \
  --tests "com.kazumaproject.markdownhelperkeyboard.ime_service.FloatingDictionaryInputTargetTest" \
  --tests "com.kazumaproject.markdownhelperkeyboard.ime_service.FloatingTenkeySizingTest" \
  --tests "com.kazumaproject.markdownhelperkeyboard.ime_service.ComposingTextArbiterTest" \
  --tests "com.kazumaproject.markdownhelperkeyboard.ime_service.EditorMutationRevisionTest" \
  --tests "com.kazumaproject.markdownhelperkeyboard.ime_service.DirectCommitPolicyTest" \
  --tests "com.kazumaproject.markdownhelperkeyboard.ime_service.QwertyEnglishDirectInputPolicyTest" \
  --tests "com.kazumaproject.markdownhelperkeyboard.ime_service.QwertyGlideCommitPolicyTest" \
  --tests "com.kazumaproject.markdownhelperkeyboard.ime_service.CandidateRefreshCoordinatorTest" \
  --tests "com.kazumaproject.markdownhelperkeyboard.ime_service.MushroomTargetTest" \
  :app:testLiteStandardDebugUnitTest \
  --tests "com.kazumaproject.markdownhelperkeyboard.ime_service.PreeditStateOrderingContractTest" \
  --tests "com.kazumaproject.markdownhelperkeyboard.ime_service.ImeServiceInvariantContractTest" \
  --tests "com.kazumaproject.markdownhelperkeyboard.ime_service.state.PreeditCompositionStateTest" \
  --tests "com.kazumaproject.markdownhelperkeyboard.ime_service.ConversionRangeAndTailStateRegressionTest" \
  --tests "com.kazumaproject.markdownhelperkeyboard.ime_service.LongTextCursorJumpAndOrphanedComposingTest" \
  --tests "com.kazumaproject.markdownhelperkeyboard.ime_service.PhysicalKeyboardCandidateSessionTest"
```

### Manual CI Workflow
GitHub Actions workflow `.github/workflows/ime-unit-regression.yml` is intentionally **manual-only**
(`workflow_dispatch`) so it never slows down everyday PRs. Trigger it from the Actions tab before
releases or after large IME refactors.
