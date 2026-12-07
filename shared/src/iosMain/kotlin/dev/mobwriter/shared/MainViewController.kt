package dev.mobwriter.shared

import androidx.compose.ui.window.ComposeUIViewController
import platform.UIKit.UIViewController

/** iOS 壳的入口，Swift 侧以 `MainViewControllerKt.MainViewController()` 调用。 */
@Suppress("FunctionName", "unused")
fun MainViewController(): UIViewController = ComposeUIViewController { MobWriterShell() }
