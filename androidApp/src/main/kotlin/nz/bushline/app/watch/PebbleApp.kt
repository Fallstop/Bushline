package nz.bushline.app.watch

import android.content.Context
import android.content.Intent
import io.rebble.pebblekit2.client.DefaultPebbleAndroidAppPicker

/** Opens the Pebble app this phone's watch is paired with, or null if it is no longer there. */
internal suspend fun pebbleApp(context: Context): Intent? =
    DefaultPebbleAndroidAppPicker.getInstance(context).getCurrentlySelectedApp()?.let(context.packageManager::getLaunchIntentForPackage)
