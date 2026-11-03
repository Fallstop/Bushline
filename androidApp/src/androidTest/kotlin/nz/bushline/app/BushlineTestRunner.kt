package nz.bushline.app

import android.app.Application
import android.content.Context
import androidx.test.runner.AndroidJUnitRunner

/**
 * Marks the first-run welcome as seen before the app starts, so tests that launch MainActivity open on
 * Home as an existing user would. FirstRunTest draws the welcome page directly.
 */
class BushlineTestRunner : AndroidJUnitRunner() {
    override fun callApplicationOnCreate(app: Application) {
        app.getSharedPreferences("map", Context.MODE_PRIVATE).edit().putBoolean("welcomed", true).commit()
        super.callApplicationOnCreate(app)
    }
}
