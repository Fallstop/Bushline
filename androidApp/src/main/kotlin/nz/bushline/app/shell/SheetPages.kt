package nz.bushline.app.shell

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import nz.bushline.app.pack.PackState
import nz.bushline.app.panels.AddLayerPage
import nz.bushline.app.panels.AlignPage
import nz.bushline.app.panels.CreditsPanel
import nz.bushline.app.panels.FollowPanel
import nz.bushline.app.panels.HomePage
import nz.bushline.app.panels.HutPage
import nz.bushline.app.panels.LayersPage
import nz.bushline.app.panels.LibraryPage
import nz.bushline.app.panels.AreaPage
import nz.bushline.app.panels.NewAreaPage
import nz.bushline.app.panels.NoticesPage
import nz.bushline.app.panels.OfflinePage
import nz.bushline.app.panels.PinPage
import nz.bushline.app.panels.PlacePage
import nz.bushline.app.panels.PlanPage
import nz.bushline.app.panels.PositionPage
import nz.bushline.app.panels.SavedRoutePage
import nz.bushline.app.panels.SectionPicker
import nz.bushline.app.panels.TrackPage
import nz.bushline.app.panels.WalkPage

/** How a page leaves: back to the page under it, shown as a back arrow when that page is not the map. */
data class PageNav(val back: () -> Unit, val nested: Boolean)

@Composable
fun ColumnScope.SheetPages(route: Route, state: ShellState, pack: PackState, actions: ShellActions, live: LiveUi) {
    val ready = (pack as? PackState.Ready)?.pack
    val index = state.stack.indexOf(route)
    val nav = PageNav(back = { actions.update { it.back() } }, nested = index > 1)
    when (route) {
        Route.Home -> if (live.recording != null) FollowPanel(state, live, ready, actions) else HomePage(state, ready, actions, live)
        Route.Plan -> PlanPage(state, ready, actions, live)
        Route.Library -> LibraryPage(pack, actions, live, nav)
        Route.Layers -> LayersPage(state, ready, actions, live, nav)
        Route.AddLayer -> AddLayerPage(actions, nav)
        is Route.Align -> AlignPage(route.uri, actions, nav)
        Route.Offline -> OfflinePage(state, live, actions, nav)
        Route.NewArea -> NewAreaPage(actions, nav)
        is Route.Area -> AreaPage(route.id, state, actions, nav)
        Route.Position -> PositionPage(state, actions, live, nav)
        Route.Credits -> CreditsPanel(pack, nav, live.imagery)
        Route.Notices -> NoticesPage(nav)
        is Route.Hut -> HutPage(route.id, ready, actions, live, nav)
        is Route.Track -> TrackPage(route.id, ready, actions, nav)
        is Route.Follow -> SectionPicker(route.trackId, state, ready, actions, live, nav)
        is Route.Pin -> PinPage(route.at, ready, actions, live, nav)
        is Route.Place -> PlacePage(route.id, state, ready, actions, live, nav)
        is Route.SavedRoute -> SavedRoutePage(route.id, state, ready, actions, live, nav)
        is Route.Recording -> WalkPage(route.id, state, actions, live, nav)
    }
}
