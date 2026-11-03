package nz.bushline.app.panels

import androidx.compose.runtime.Composable

/**
 * Where the Library's "Import GPX" button gets its action. GPX import lands separately
 * (`t3/gpx-import`); until then this is null, which hides the button. Merging it means returning
 * `gpxPicker()` here.
 */
@Composable
fun importGpx(): (() -> Unit)? = null
