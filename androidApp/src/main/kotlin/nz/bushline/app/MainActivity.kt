package nz.bushline.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import nz.bushline.app.shell.BushlineScreen
import nz.bushline.app.shell.ShellViewModel
import nz.bushline.app.theme.AlidadeTheme

class MainActivity : ComponentActivity() {
    private val viewModel: ShellViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent { AlidadeTheme { BushlineScreen(viewModel) } }
    }
}
