package com.hermes.mobile.runtime

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors

/** 运行日志：内存里保留最近 500 行，同时追加写入 files/logs/engine.log。 */
object RuntimeLogger {

    private const val MAX_LINES = 500
    private const val MAX_FILE_BYTES = 2L * 1024 * 1024

    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines

    private var logFile: File? = null

    // 日志会从主线程（WebView 回调）、dsh 启动线程、安装线程同时写入：
    // SimpleDateFormat 不是线程安全的，并发格式化会写坏时间戳；落盘也挪到单线程队列，
    // 避免主线程上的每条 console 日志都做一次文件打开/写入
    private val timeFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
    private val writer = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "runtime-log").apply { isDaemon = true }
    }

    fun init(context: Context) {
        logFile = RuntimePaths.logFile
        logFile?.parentFile?.mkdirs()
        // 进程重启后把落盘的历史读回内存，否则日志页只剩本次进程的新行
        runCatching {
            val file = logFile ?: return
            if (file.exists()) _lines.value = file.readLines().takeLast(MAX_LINES)
        }
    }

    fun append(line: String) {
        val stamped = "${timeFormat.format(LocalTime.now())}  $line"
        // 同时写 logcat：release 包拿不到应用私有目录，出问题时只能靠系统日志定位
        android.util.Log.i("Harnel", line)
        _lines.update { (it + stamped).takeLast(MAX_LINES) }
        val file = logFile ?: return
        writer.execute {
            runCatching {
                if (file.exists() && file.length() > MAX_FILE_BYTES) {
                    file.delete()
                }
                file.appendText(stamped + "\n")
            }
        }
    }

    fun clear() {
        _lines.value = emptyList()
        // 只清空内容，保留文件本身，后续日志继续追加
        writer.execute { runCatching { logFile?.writeText("") } }
    }
}
