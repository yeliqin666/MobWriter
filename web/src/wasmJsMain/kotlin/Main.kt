// main() 留在根包（文件不写 package）：Kotlin/Wasm 的 executable 从模块根部找入口。

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ComposeViewport
import dev.mobwriter.shared.MobWriterShell

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    // 挂载点 id 与 index.html 里的 <div id="composeApp"> 一致。
    ComposeViewport(viewportContainerId = "composeApp") {
        MobWriterShell()
    }
}
