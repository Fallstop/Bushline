package nz.bushline.app.panels

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import nz.bushline.app.shell.*
import nz.bushline.app.theme.Icons
import nz.bushline.shared.plan.Exchange

@Composable
fun ColumnScope.ImageAdjustmentPage(fit: ImageAdjustment, actions: ShellActions, nav: PageNav) {
    LaunchedEffect(fit) { actions.frame(fit.bounds()) }
    val selected = fit.selected
    PeekArea {
        if (selected >= 0) {
            Header("Corner ${selected + 1}", when {
                fit.invalid -> "That position would fold the image."
                else -> "Enter latitude and longitude or an NZTM grid reference."
            }, nav)
            LayerField(fit.entry, "Corner coordinates", KeyboardType.Text, fit::typeCoordinates)
            val point = if (fit.entry == Exchange.coordinates(fit.points[selected])) fit.points[selected] else Exchange.parse(fit.entry)
            ActionRow {
                ActionButton("Set corner", Icons.Check, primary = true, enabled = point != null, onClick = {
                    if (point != null && fit.move(selected, point)) fit.select(-1)
                })
                ActionButton("Cancel", null, onClick = { fit.select(-1) })
            }
            return@PeekArea
        }

        Header("Adjust corners", when {
            fit.missing -> "Can’t open this picture. Check that it’s still on the phone."
            fit.saveFailed -> "Can’t save the changes. Check the layer and available storage."
            fit.invalid -> "Keep the edges from crossing."
            else -> "Drag a corner or tap it to enter coordinates."
        }, nav)
        ActionRow {
            ActionButton(if (fit.saving) "Saving…" else "Save", Icons.Check, primary = true,
                enabled = fit.changed && !fit.saving && !fit.missing && !fit.invalid,
                modifier = Modifier.testTag("save-corners"), onClick = {
                    fit.saving = true
                    actions.live.yours.alignImage(fit.layer, fit.points) { ok ->
                        fit.saving = false
                        fit.saveFailed = !ok
                        if (ok) actions.update { s -> if ((s.route as? Route.Align.Edit)?.fit === fit) s.back() else s }
                    }
                })
            RoundIcon(Icons.Undo, "Undo corner move", fit::undo, enabled = fit.canUndo && !fit.saving)
            RoundIcon(Icons.Frame, "Fit image", { actions.frame(fit.bounds()) })
            MoreMenu("image alignment", buildList {
                for (i in 0..3) add(MenuChoice("Corner ${i + 1} coordinates", Icons.Pin) { fit.select(i) })
                if (fit.changed) add(MenuChoice("Reset to saved corners", Icons.Undo) { fit.reset() })
                add(MenuChoice("Cancel", Icons.Close, nav.back))
            }, plain = false)
        }
    }
}
