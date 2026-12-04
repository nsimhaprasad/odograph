package `in`.odograph.tracker.ui

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Whether decoration that never stops moving may run: the battery's drifting ions, the pulse of
 * the cell a charger is filling.
 *
 * Off unless the app turns it on. A looping animation never lets a test's clock go idle, so every
 * layout suite that renders the driving screen on its own would wait forever; they get a still
 * frame instead, drawn at a fixed point in the loop, which is all a layout check needs.
 */
val LocalAmbientMotion = staticCompositionLocalOf { false }
