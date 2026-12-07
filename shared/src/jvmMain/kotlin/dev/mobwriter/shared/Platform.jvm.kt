package dev.mobwriter.shared

actual val platformName: String = "${System.getProperty("os.name")} ${System.getProperty("os.version")}"
