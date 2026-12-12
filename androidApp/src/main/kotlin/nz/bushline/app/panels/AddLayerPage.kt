package nz.bushline.app.panels

import androidx.core.net.toUri
import android.graphics.PointF
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import nz.bushline.app.map.MapBridge
import nz.bushline.app.shell.PageNav
import nz.bushline.app.shell.PeekArea
import nz.bushline.app.shell.Route
import nz.bushline.app.shell.ShellActions
import nz.bushline.app.theme.Alidade
import nz.bushline.app.theme.Icons
import nz.bushline.app.theme.Type
import nz.bushline.shared.plan.UserLayer
import java.util.UUID

/** Two ways to bring your own map: a live XYZ tile service, or a picture you line up and pin. */
@Composable
fun ColumnScope.AddLayerPage(actions: ShellActions, nav: PageNav) {
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let { u -> actions.update { it.open(Route.Align.New(u.toString())) } }
    }
    PeekArea { Header("Add a layer", null, nav) }
    Section("A picture of a map")
    Text("A scan, a photo of a sign board or an old map. You line the map up under it, then pin it.", style = Type.meta)
    ActionRow { ActionButton("Choose a picture", Icons.Image, primary = true, onClick = {
        pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }) }
    Section("An online map")
    Text("The address of a tile service, with {z}, {x} and {y} where the tile numbers go.", style = Type.meta)
    LayerField(name, "Name", KeyboardType.Text) { name = it }
    LayerField(url, "https://…/{z}/{x}/{y}.png", KeyboardType.Uri) { url = it; problem = null }
    problem?.let { Text(it, style = Type.small.copy(color = Alidade.MarkerInk), modifier = Modifier.padding(top = 6.dp)) }
    ActionRow { ActionButton("Add", Icons.Plus, onClick = {
        if (!UserLayer.validTileUrl(url)) problem = "Needs https:// and {z}, {x} and {y} in that order."
        else {
            actions.live.yours.putLayer(UserLayer(UUID.randomUUID().toString(), name.ifBlank { url.substringAfter("://").substringBefore('/') },
                UserLayer.Kind.TILES, url = url.trim()))
            nav.back()
        }
    }) }
    Note("Online maps need signal: they aren't saved for offline use. Check the service's terms allow this.")
}

@Composable
internal fun LayerField(value: String, hint: String, type: KeyboardType, onChange: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp).background(Alidade.Tint, RoundedCornerShape(12.dp)).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) Text(hint, style = Type.body.copy(color = Alidade.Ink3), maxLines = 1)
            BasicTextField(value, onChange, singleLine = true, textStyle = Type.body.copy(color = Alidade.Ink), cursorBrush = SolidColor(Alidade.Marker),
                keyboardOptions = KeyboardOptions(keyboardType = type), decorationBox = CenteredField,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { contentDescription = hint })
        }
    }
}

/**
 * The picture stays fixed on screen while the map moves beneath it: pan, zoom and twist the map
 * until they agree, then pin. Its corners are read back through the map's own projection.
 */
@Composable
fun ColumnScope.AlignPage(route: Route.Align.New, actions: ShellActions, nav: PageNav) {
    var name by rememberSaveable(route.uri) { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val failed by route.failed
    val rect by route.preview
    PeekArea {
        Header("Line up the map", when {
            failed -> "Can’t open this picture. Choose a different image."
            rect == null -> "Preparing the picture…"
            else -> "Move and turn the map under the picture."
        }, nav)
        if (failed) {
            ActionRow { ActionButton("Go back", Icons.Back, primary = true, onClick = nav.back) }
            return@PeekArea
        }
        LayerField(name, "Name this layer", KeyboardType.Text) { name = it }
        problem?.let { Text(it, style = Type.small.copy(color = Alidade.MarkerInk), modifier = Modifier.padding(top = 6.dp)) }
        ActionRow {
            ActionButton(if (busy) "Pinning…" else "Pin it here", Icons.Pin, primary = true, enabled = !busy && rect != null, onClick = {
                val r = rect ?: return@ActionButton
                val project = MapBridge.fromScreen
                if (project == null) { problem = "The map isn’t ready yet."; return@ActionButton }
                val corners = listOf(PointF(r.left, r.top), PointF(r.right, r.top), PointF(r.right, r.bottom), PointF(r.left, r.bottom)).map(project)
                if (!nz.bushline.app.library.validImageCorners(corners)) {
                    problem = "Zoom in until the picture fits on one side of the date line."
                    return@ActionButton
                }
                problem = null
                busy = true
                actions.live.yours.pinImage(route.uri.toUri(), name, corners) { ok ->
                    busy = false
                    if (ok) actions.update { if (it.route == route) it.back().back() else it }
                    else problem = "Can’t pin this image. Check that it’s under 40 MB and the phone has free space."
                }
            })
        }
    }
}
