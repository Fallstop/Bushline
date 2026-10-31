package nz.bushline.spike.terrain.scene

import android.graphics.Bitmap
import nz.bushline.spike.terrain.elevation.HeightGrid
import java.io.File

/** Writes the synthetic drape to app-private storage once, so WorldWind loads it like any local raster file. */
object DrapeFile {
    const val SIZE_PX = 1024

    fun ensure(dir: File, grid: HeightGrid): File {
        val file = File(dir, "drape-${grid.provenance.sourceId}-$SIZE_PX.png")
        if (file.isFile && file.length() > 0) return file
        dir.mkdirs()
        val pixels = DrapeRasterizer.rasterize(grid, SIZE_PX, SIZE_PX)
        val bitmap = Bitmap.createBitmap(pixels, SIZE_PX, SIZE_PX, Bitmap.Config.ARGB_8888)
        val tmp = File(dir, file.name + ".tmp")
        tmp.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        check(tmp.renameTo(file)) { "Could not activate $file" }
        return file
    }
}
