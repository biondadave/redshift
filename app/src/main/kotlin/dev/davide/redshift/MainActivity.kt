package dev.davide.redshift

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import dev.davide.redshift.ui.RedshiftApp
import dev.davide.redshift.ui.RedshiftTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            RedshiftTheme { RedshiftApp() }
        }
    }
}
