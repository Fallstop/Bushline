package nz.bushline.app.shell

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import nz.bushline.app.panels.AddLayerPage
import nz.bushline.app.panels.AlignPage
import nz.bushline.app.panels.AboutPage
import nz.bushline.app.panels.FollowPanel
import nz.bushline.app.panels.HomePage
import nz.bushline.app.panels.DocWalkPage
import nz.bushline.app.panels.HutPage
import nz.bushline.app.panels.ImportPage
import nz.bushline.app.panels.LayersPage
import nz.bushline.app.panels.LibraryPage
import nz.bushline.app.panels.AreaPage
import nz.bushline.app.panels.NewAreaPage
import nz.bushline.app.panels.OfflinePage
import nz.bushline.app.panels.PinPage
import nz.bushline.app.panels.PlacePage
import nz.bushline.app.panels.PlanPage
import nz.bushline.app.panels.PositionPage
import nz.bushline.app.panels.SavedRoutePage
import nz.bushline.app.panels.FollowPage
import nz.bushline.app.panels.TrackPage
import nz.bushline.app.panels.WalkPage
import nz.bushline.app.panels.YourLayersPage
import nz.bushline.app.panels.YoursListPage
import nz.bushline.app.panels.WelcomePage
import nz.bushline.app.panels.LocationAskPage

/** How a page leaves: back to the page under it, shown as a back arrow when that page is not the map. */
data class PageNav(val back: () -> Unit, val nested: Boolean)

@Composable
fun ColumnScope.SheetPages(route: Route, state: ShellState, actions: ShellActions, live: LiveUi) {
    val doc = live.doc
    val index = state.stack.indexOf(route)
    val nav = PageNav(back = { actions.update { it.back() } }, nested = index > 1)
    when (route) {
        Route.Home -> if (live.recording != null) FollowPanel(state, live, doc, actions) else HomePage(state, doc, actions, live)
        Route.Welcome -> WelcomePage(actions, live, live.hasServer)
        is Route.LocationAsk -> LocationAskPage(route.why, actions, live)
        Route.Plan -> PlanPage(state, doc, actions, live)
        Route.Library -> LibraryPage(actions, live, nav)
        is Route.Yours -> YoursListPage(route.kind, state, actions, live, nav)
        Route.YourLayers -> YourLayersPage(actions, live, nav)
        Route.Layers -> LayersPage(state, actions, live, nav)
        Route.AddLayer -> AddLayerPage(actions, nav)
        is Route.Align -> AlignPage(route.uri, actions, nav)
        Route.Offline -> OfflinePage(state, actions, nav)
        Route.NewArea -> NewAreaPage(actions, nav)
        is Route.Area -> AreaPage(route.id, state, actions, nav)
        Route.Position -> PositionPage(state, actions, live, nav)
        Route.About -> AboutPage(state, live, nav)
        is Route.Hut -> HutPage(route.id, doc, actions, live, nav)
        is Route.Track -> TrackPage(route.id, doc, actions, live, nav)
        is Route.DocWalk -> DocWalkPage(route.id, doc, actions, live, nav)
        is Route.Follow -> FollowPage(route.trackId, state, doc, actions, live, nav)
        is Route.Pin -> PinPage(route.at, doc, actions, live, nav)
        is Route.Place -> PlacePage(route.id, state, doc, actions, live, nav)
        is Route.SavedRoute -> SavedRoutePage(route.id, state, doc, actions, live, nav)
        is Route.Recording -> WalkPage(route.id, state, actions, live, nav)
        is Route.ImportGpx -> ImportPage(route.id, state, actions, live, nav)
    }
}
