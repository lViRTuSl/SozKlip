package com.virtus.sozklip

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.viewmodel.compose.viewModel
import com.virtus.sozklip.ui.App
import com.virtus.sozklip.ui.SozTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { SozTheme { val vm: com.virtus.sozklip.AppViewModel = viewModel(); App(vm) } }
    }
}
