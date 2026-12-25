@file:JvmName("LazyDslKx")

package androidx.compose.foundation.lazy

import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.ui.scroll.rememberPersistentLazyListState

/**
 * Binary-compatible wrapper for [LazyColumn] that defaults to a persistent
 * [LazyListState] so every scrollable screen resumes at its previous scroll
 * position after opening a channel, switching tabs, or pressing Back.
 */
@Composable
@JvmName("LazyColumn")
fun PersistentLazyColumn(
    modifier: Modifier = Modifier,
    state: LazyListState = rememberPersistentLazyListState(),
    contentPadding: PaddingValues = PaddingValues(0.dp),
    reverseLayout: Boolean = false,
    verticalArrangement: Arrangement.Vertical =
        if (!reverseLayout) Arrangement.Top else Arrangement.Bottom,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    flingBehavior: FlingBehavior = ScrollableDefaults.flingBehavior(),
    userScrollEnabled: Boolean = true,
    content: LazyListScope.() -> Unit
) {
    val isSettingsLazyColumn = content.javaClass.name.startsWith("com.example.ui.screens.SettingsScreenKt")
    val resolvedContent: LazyListScope.() -> Unit = if (isSettingsLazyColumn) {
        {
            content()
            item(key = "section_check_updates") {
                com.example.premium.RenderSettingsCheckUpdatesSection()
            }
        }
    } else {
        content
    }
    LazyColumn(
        modifier = modifier,
        state = state,
        contentPadding = contentPadding,
        reverseLayout = reverseLayout,
        verticalArrangement = verticalArrangement,
        horizontalAlignment = horizontalAlignment,
        flingBehavior = flingBehavior,
        userScrollEnabled = userScrollEnabled,
        content = resolvedContent
    )
}

/**
 * Binary-compatible forwarding wrapper for [LazyRow].
 */
@Composable
@JvmName("LazyRow")
fun ForwardingLazyRow(
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    contentPadding: PaddingValues = PaddingValues(0.dp),
    reverseLayout: Boolean = false,
    horizontalArrangement: Arrangement.Horizontal =
        if (!reverseLayout) Arrangement.Start else Arrangement.End,
    verticalAlignment: Alignment.Vertical = Alignment.Top,
    flingBehavior: FlingBehavior = ScrollableDefaults.flingBehavior(),
    userScrollEnabled: Boolean = true,
    content: LazyListScope.() -> Unit
) {
    LazyRow(
        modifier = modifier,
        state = state,
        contentPadding = contentPadding,
        reverseLayout = reverseLayout,
        horizontalArrangement = horizontalArrangement,
        verticalAlignment = verticalAlignment,
        flingBehavior = flingBehavior,
        userScrollEnabled = userScrollEnabled,
        content = content
    )
}
