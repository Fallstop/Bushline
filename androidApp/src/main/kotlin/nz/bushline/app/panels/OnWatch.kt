package nz.bushline.app.panels

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import nz.bushline.app.shell.LiveUi
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.theme.Icons
import nz.bushline.app.watch.WatchShow
import nz.bushline.app.watch.pebbleApp

/** For the "⋯" of a page with a line. None on a phone without a watch, or without the Pebble app that speaks to it. */
@Composable
internal fun showOnWatch(live: LiveUi, actions: ShellActions, wish: () -> WatchShow.Wish): List<MenuChoice> {
    if (!live.watch) return emptyList()
    val context = LocalContext.current
    val paired by produceState(false) { value = pebbleApp(context) != null }
    return if (paired) listOf(MenuChoice("Show on watch", Icons.Watch) { actions.live.showOnWatch(wish()) }) else emptyList()
}
