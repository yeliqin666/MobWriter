package dev.mobwriter.app

import android.content.Intent
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import dev.mobwriter.app.data.PrivateAccountStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.mobwriter.app.ui.MobWriterApp
import dev.mobwriter.app.ui.ensureMathEngine

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        finishAuthorization(intent)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        window.isStatusBarContrastEnforced = false
        window.isNavigationBarContrastEnforced = false
        ensureMathEngine(this)
        setContent {
            MobWriterApp()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        finishAuthorization(intent)
    }

    private fun finishAuthorization(intent: Intent) {
        val uri = intent.data ?: return
        if (uri.scheme == "mobwriter" && uri.host == "connect" && uri.path == "/server") {
            val address = uri.getQueryParameter("url") ?: return
            val normalized = runCatching { dev.mobwriter.app.core.sync.SyncClient.normalize(address) }.getOrNull() ?: return
            dev.mobwriter.app.data.SuggestedServer.value = normalized
            intent.data = null
            return
        }
        if (uri.scheme != "mobwriter" || uri.host != "oauth" || uri.path != "/finish") return
        val receipt = uri.getQueryParameter("receipt")?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{43}")) } ?: return
        intent.data = null
        val account = PrivateAccountStore(this).load() ?: return
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { account.api().confirmAuthorization(receipt) } }
            val message = result.exceptionOrNull()?.localizedMessage ?: "托管账号已绑定"
            Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
            if (result.isSuccess) dev.mobwriter.app.data.HostingChanges.value++
        }
    }
}
