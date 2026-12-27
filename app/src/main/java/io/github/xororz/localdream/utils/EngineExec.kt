package io.github.xororz.localdream.utils

import android.content.Context
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * et.284: 统一启动原生引擎。
 *
 * 部分 32 位 ROM 把 APK 解压出的 nativeLibraryDir 文件挂成不可执行权限，
 * 仅调用 setExecutable() 在只读目录上会失败，导致 32 位设备一进入生成就直接
 * “无法启动引擎”。这里在权限不足或首次 exec 报 Permission denied 时，将当前
 * 引擎二进制复制到应用可写目录再 chmod + 启动；64 位设备仍优先直接执行原路径，
 * 不增加复制开销。
 */
object EngineExec {
    private const val TAG = "EngineExec"
    private const val CACHE_DIR = "engine_exec_cache"

    fun ensureExecutable(context: Context, source: File): File {
        if (!source.isFile) return source
        if (source.canExecute()) return source
        runCatching {
            source.setReadable(true, false)
            source.setExecutable(true, false)
        }.onFailure { Log.w(TAG, "setExecutable failed: ${it.message}") }
        if (source.canExecute()) return source
        return copyToWritableCache(context, source)
    }

    fun start(context: Context, command: List<String>, directory: File, env: Map<String, String>): Process {
        val original = File(command.firstOrNull().orEmpty())
        val prepared = ensureExecutable(context, original)
        val mutable = command.toMutableList()
        if (mutable.isNotEmpty()) mutable[0] = prepared.absolutePath

        fun build(): ProcessBuilder = ProcessBuilder(mutable).apply {
            directory(directory)
            redirectErrorStream(true)
            environment().putAll(env)
        }

        return try {
            build().start()
        } catch (first: IOException) {
            val msg = first.message.orEmpty()
            val permissionProblem = msg.contains("Permission", true) || msg.contains("Cannot run", true) ||
                msg.contains("EACCES", true) || msg.contains("exec", true)
            if (!permissionProblem || original.absolutePath == prepared.absolutePath) throw first
            // 直接 exec 失败时，强制复制一份到可写目录再试一次（应对只读 nativeLibraryDir）。
            val fallback = copyToWritableCache(context, original, force = true)
            mutable[0] = fallback.absolutePath
            Log.w(TAG, "native dir engine failed (${first.message}); retry from ${fallback.absolutePath}")
            try {
                build().start()
            } catch (second: IOException) {
                second.addSuppressed(first)
                throw second
            }
        }
    }

    @Synchronized
    private fun copyToWritableCache(context: Context, source: File, force: Boolean = false): File {
        val dir = File(context.filesDir, CACHE_DIR).apply { mkdirs() }
        val dst = File(dir, source.name)
        if (force || !dst.isFile || dst.length() != source.length()) {
            val tmp = File(dir, source.name + ".tmp")
            source.inputStream().use { input ->
                FileOutputStream(tmp).use { output -> input.copyTo(output, 1 shl 16) }
            }
            if (dst.exists()) dst.delete()
            if (!tmp.renameTo(dst)) {
                tmp.copyTo(dst, overwrite = true)
                tmp.delete()
            }
        }
        runCatching {
            dst.setReadable(true, false)
            dst.setExecutable(true, false)
        }.onFailure { Log.w(TAG, "chmod copied engine failed: ${it.message}") }
        if (!dst.isFile || dst.length() != source.length()) {
            throw IOException("复制 ${source.name} 失败，存储空间不足或应用目录不可写")
        }
        return dst
    }
}