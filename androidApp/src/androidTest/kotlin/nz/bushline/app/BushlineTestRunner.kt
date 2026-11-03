package nz.bushline.app

import android.app.Application
import android.content.Context
import androidx.test.runner.AndroidJUnitRunner

/**
 * Marks the first-run welcome as seen before the app starts, so tests open on Home as an existing user
 * would. [FirstRunTest] clears the mark itself to see the welcome.
 */
class BushlineTestRunner : AndroidJUnitRunner() {
    override fun callApplicationOnCreate(app: Application) {
        app.getSharedPreferences("map", Context.MODE_PRIVATE).edit().putBoolean("welcomed", true).commit()
        super.callApplicationOnCreate(app)
    }
}
