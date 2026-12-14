package com.kotobalens.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * A scroll wheel like the phone's clock app: spin it, it settles on one option in the middle band.
 * Options further from the middle tilt away, shrink and fade, and each step gives a light tick.
 * Tap an option to spin to it. [onSelect] runs once the wheel has come to rest.
 */
@Composable
fun WheelPicker(
    options: List<Pair<String, String>>,
    selected: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    visibleItems: Int = 5,
    itemHeight: Dp = 48.dp,
) {
    val selectedIndex = options.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    val state = rememberLazyListState(selectedIndex)
    val fling = rememberSnapFlingBehavior(lazyListState = state)
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val itemPx = with(LocalDensity.current) { itemHeight.toPx() }
    val select by rememberUpdatedState(onSelect)
    val current by rememberUpdatedState(selected)

    // The option in the middle band right now (while spinning, too)
    val center by remember {
        derivedStateOf {
            (state.firstVisibleItemIndex + if (state.firstVisibleItemScrollOffset > itemPx / 2) 1 else 0)
                .coerceIn(0, options.lastIndex)
        }
    }
    // A tick for every option that passes the middle
    LaunchedEffect(state) {
        snapshotFlow { center }.distinctUntilChanged().collect {
            if (state.isScrollInProgress) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }
    // Choose when the wheel comes to rest
    LaunchedEffect(state) {
        snapshotFlow { state.isScrollInProgress }.distinctUntilChanged().filter { !it }.collect {
            options.getOrNull(center)?.let { (id, _) -> if (id != current) select(id) }
        }
    }
    // Follow a choice made elsewhere
    LaunchedEffect(selectedIndex) {
        if (!state.isScrollInProgress && center != selectedIndex) state.animateScrollToItem(selectedIndex)
    }

    val bg = K.AppBg
    Box(modifier.fillMaxWidth().height(itemHeight * visibleItems), contentAlignment = Alignment.Center) {
        // The middle band
        Box(Modifier.fillMaxWidth().height(itemHeight).background(K.ElementBg, K.control))
        LazyColumn(
            state = state,
            flingBehavior = fling,
            contentPadding = PaddingValues(vertical = itemHeight * (visibleItems / 2)),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxSize(),
        ) {
            itemsIndexed(options, key = { _, o -> o.first }) { i, (id, text) ->
                val isCenter = i == center
                Box(
                    Modifier.fillMaxWidth().height(itemHeight)
                        .graphicsLayer {
                            // How many steps this option is from the middle (fractional while spinning)
                            val scrolled = state.firstVisibleItemIndex + state.firstVisibleItemScrollOffset / itemPx
                            val d = i - scrolled
                            val far = abs(d).coerceAtMost(3f)
                            rotationX = (-d * 22f).coerceIn(-70f, 70f)     // the drum's curve
                            cameraDistance = 12f * density
                            scaleX = 1f - 0.12f * far; scaleY = scaleX
                            alpha = (1f - 0.32f * far).coerceAtLeast(0.08f)
                        }
                        .semantics { this.selected = isCenter }
                        .clickable(role = Role.RadioButton, onClickLabel = text) { scope.launch { state.animateScrollToItem(i) } },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(text, style = MaterialTheme.typography.titleMedium,
                        fontWeight = if (isCenter) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (isCenter) K.Text else K.TextMuted)
                }
            }
        }
        // Fade the top and bottom edges into the page, like a drum turning away
        Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(itemHeight * 1.4f)
            .background(Brush.verticalGradient(listOf(bg, Color.Transparent))))
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(itemHeight * 1.4f)
            .background(Brush.verticalGradient(listOf(Color.Transparent, bg))))
    }
}
