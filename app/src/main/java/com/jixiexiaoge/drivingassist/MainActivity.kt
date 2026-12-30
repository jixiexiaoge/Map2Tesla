package com.jixiexiaoge.drivingassist

import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.viewModels
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import com.jixiexiaoge.drivingassist.ui.theme.NavipilotTheme
import timber.log.Timber

/**
 * Tesla map projection app entry point.
 */
class MainActivity : ComponentActivity() {
    private val exit by viewModels<ExitViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Timber.treeCount == 0) {
            Timber.plant(Timber.DebugTree())
        }
        enableEdgeToEdge()
        setContent {
            NavipilotTheme {
                if (!exit.exiting) {
                    ProjectionHome()
                } else {
                    BackHandler { }
                    AlertDialog(
                        onDismissRequest = {},
                        confirmButton = {},
                        text = { Text(tr("正在关闭应用和后台服务…", "Closing apps and services…")) },
                    )
                    val warning = tr("部分后台应用或服务未能关闭", "Some apps or services could not be stopped")
                    LaunchedEffect(exit.finished) {
                        if (exit.finished) {
                            if (exit.incomplete) Toast.makeText(applicationContext, warning, Toast.LENGTH_LONG).show()
                            finishAndRemoveTask()
                        }
                    }
                }
            }
        }
    }
}