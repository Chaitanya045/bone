# Search-open suggestions flicker (#2, 2026-12-12)

## Root causes (read in source: `BoneSearchController.java`, `SuggestionListViewBinder.java`, `main.xml`)

1. **Alpha drop at IME animation frame 0:** `onOmniboxFocusChanged(true)` makes `OmniboxSuggestionsContainer` visible at `alpha = 1f` before Android dispatches `WindowInsetsAnimation`. On the first `onProgress` frame (`frac == 0f`), `BoneSearchController` set `suggestions.setAlpha(Math.min(1f, frac * 1.5f))`, blinking the suggestions container out to `0f` for 1–2 frames before fading it back in.
2. **Premature `translationY` reset at animation end:** `resetSuggestionsAfterRelayout()` called `clearPendingSuggestionsTx()` first, which unconditionally set `mSuggestions.setTranslationY(0f)` and made `Math.abs(suggestions.getTranslationY()) < 0.5f` short-circuit immediately—so the relayout listener was never registered and `translationY` snapped before `DeferredIMEWindowInsetApplicationCallback` shrank the container height.
3. **First-open lookup throttle:** `openSearch()` -> `showSearchBackdrop()` called `suggestionsView()` before `AsyncViewStub` inflated `OmniboxSuggestionsContainer`, arming the 120 ms negative-cache throttle and causing `onProgress` to miss `suggestions` during the first half of the first search open.

## Fix

- Keep `suggestions` (and `mSearchBackdrop` when active) at `alpha = 1f` throughout `mAnimatingShow` (`onStart` and `onProgress`), translating smoothly with `-liftAboveNav`.
- Split `cancelPendingSuggestionsTxListener()` from `clearPendingSuggestionsTx()` so `resetSuggestionsAfterRelayout()` removes any stale listener without zeroing `translationY` before the container's height changes.
- Check direct children of `mControls.getParent()` (`CoordinatorLayout`) in `suggestionsView()` before falling back to the throttled root-view scan.
