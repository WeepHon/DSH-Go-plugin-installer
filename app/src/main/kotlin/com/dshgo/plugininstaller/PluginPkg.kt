package com.dshgo.plugininstaller

import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.util.ArrayDeque
import java.util.zip.ZipInputStream

/** 一个待安装的插件包（已在 App 缓存里解压好）。 */
data class PluginPkg(
    val name: String,
    val version: String,
    val kind: String,
    val title: String?,
    val description: String?,
    val enginesDsh: String?,
    val peers: LinkedHashMap<String, String>,
    val bundlePatch: String?,
    val manifestText: String,
    val stagingDir: File,
    val fileCount: Int,
    val totalBytes: Long,
    val promptFiles: List<String> = emptyList()
) {
    val kindLabel: String
        get() = when (kind) {
            "dshgo" -> "dsh-go 原生插件"
            "bundle" -> "Cordis 插件（bundle）"
            "prompt" -> "提示词包（Markdown）"
            else -> "普通插件依赖"
        }

    fun targetInside(env: DshEnv): String = when (kind) {
        "dshgo" -> "${env.dshHome}/dsh-go/plugins/$name"
        "prompt" -> "${env.dshHome}/AGENTS.md 或 skills/（安装时选择）"
        else -> "${env.dshHome}/local-plugins/$name-$version"
    }
}

data class PreflightResult(
    val ran: Boolean,
    val runtime: String?,
    val compatible: Boolean?,
    val requirements: String?,
    val error: String?
) {
    var exempted: Boolean = false
    val incompatible: Boolean get() = compatible == false && !exempted
}

object PluginAnalyzer {
    private const val MAX_FILES = 20000
    private const val MAX_BYTES = 256L * 1024 * 1024
    private val NAME_RE = Regex("^(@[A-Za-z0-9][A-Za-z0-9._-]*/)?[A-Za-z0-9][A-Za-z0-9._-]*$")

    fun prepareFromUri(open: (Uri) -> InputStream?, uri: Uri, opDir: File): PluginPkg {
        open(uri)?.use { input ->
            return prepareFromStream(input, opDir)
        }
        throw IllegalStateException("无法读取所选文件")
    }

    fun prepareFromStream(input: InputStream, opDir: File): PluginPkg {
        val head = ByteArray(4)
        val mark = BufferedInputStream(input)
        mark.mark(8)
        val n = mark.read(head)
        mark.reset()
        if (n < 4 || head[0] != 'P'.code.toByte() || head[1] != 'K'.code.toByte()) {
            throw IllegalStateException("这不是 zip 压缩包。可以改用「选择文件夹」安装已解压的插件。")
        }
        val extractDir = File(opDir, "extract")
        resetDir(opDir)
        extractDir.mkdirs()
        val (count, bytes) = extractZip(mark, extractDir)
        val root = locateRoot(extractDir)
            ?: return finishPrompt(opDir, extractDir, count, bytes)
        return finish(opDir, root, count, bytes)
    }

    fun prepareFromTree(tree: DocumentFile, open: (Uri) -> InputStream?, opDir: File): PluginPkg {
        resetDir(opDir)
        val extractDir = File(opDir, "extract")
        extractDir.mkdirs()
        var count = 0
        var bytes = 0L
        copyTree(tree, extractDir, open, object : CopyState {
            override fun onFile(size: Long) {
                count++
                bytes += size
                if (count > MAX_FILES) throw IllegalStateException("文件数量过多")
                if (bytes > MAX_BYTES) throw IllegalStateException("插件目录过大")
            }
        })
        val root = locateRoot(extractDir)
            ?: return finishPrompt(opDir, extractDir, count, bytes)
        return finish(opDir, root, count, bytes)
    }

    private fun finish(opDir: File, root: File, count: Int, bytes: Long): PluginPkg {
        val manifestFile = File(root, "package.json")
        val manifestText = manifestFile.readText()
        val m = try { JSONObject(manifestText) } catch (e: Exception) {
            throw IllegalStateException("package.json 不是合法 JSON：${e.message}")
        }
        val name = m.optString("name", "").trim()
        val version = m.optString("version", "").trim().ifEmpty { "0.0.0" }
        if (name.isEmpty()) throw IllegalStateException("package.json 缺少 name 字段")
        if (!NAME_RE.matches(name)) throw IllegalStateException("包名不合法：$name")

        val dshGo = m.optJSONObject("dshGo")
        val bundle = m.optJSONObject("dsh")?.optJSONObject("bundle")
        val bundlePatch = bundle?.optString("patch", "")?.takeIf { it.isNotBlank() }
        val kind = when {
            dshGo != null -> "dshgo"
            bundlePatch != null -> "bundle"
            else -> "npm"
        }
        val title = when {
            dshGo?.optJSONObject("title") != null -> dshGo.optJSONObject("title")?.optString("zh")
                ?: dshGo.optJSONObject("title")?.optString("en")
            dshGo?.optString("title")?.isNotBlank() == true -> dshGo.optString("title")
            else -> m.optString("description", "").takeIf { it.isNotBlank() }
        }
        val peers = LinkedHashMap<String, String>()
        m.optJSONObject("peerDependencies")?.let { pd ->
            for (key in pd.keys()) {
                if (key == "@deepseek-ai/dsh" || key.startsWith("@deepseek-ai/dsh-")) {
                    peers[key] = pd.optString(key, "")
                }
            }
        }
        val staging = File(opDir, "plugin-src")
        if (staging.exists()) staging.deleteRecursively()
        root.copyRecursively(staging, overwrite = true)

        Logx.i("插件包解析完成：$name@$version（$kind，$count 个文件，${bytes / 1024} KB）")
        return PluginPkg(
            name = name,
            version = version,
            kind = kind,
            title = title,
            description = m.optString("description", "").takeIf { it.isNotBlank() },
            enginesDsh = m.optJSONObject("engines")?.optString("dsh", "")?.takeIf { it.isNotBlank() },
            peers = peers,
            bundlePatch = bundlePatch,
            manifestText = m.toString(2),
            stagingDir = staging,
            fileCount = count,
            totalBytes = bytes
        )
    }

    /** 没有 package.json、但有 .md 的包按「提示词包」处理。 */
    private fun finishPrompt(opDir: File, extractDir: File, count: Int, bytes: Long): PluginPkg {
        var md = collectMarkdown(extractDir, 0)
        if (md.isEmpty()) {
            tryNestedZip(extractDir)
            md = collectMarkdown(extractDir, 0)
        }
        if (md.isEmpty()) {
            md = collectText(extractDir, 0, mdOnly = false)
            if (md.isNotEmpty()) Logx.i("没有 .md，改用文本文件作为提示词")
        }
        if (md.isEmpty()) {
            throw IllegalStateException("没有找到 package.json，也没有找到提示词文件（.md/.txt）。" + describeTree(extractDir))
        }
        val sorted = md.sortedByDescending { it.length() }
        val main = sorted.first()
        val rels = sorted.map { it.relativeTo(extractDir).invariantSeparatorsPath }
        val children = extractDir.listFiles()?.filter { it.name != "__MACOSX" } ?: emptyList()
        val rawName = if (children.size == 1) {
            val only = children.first()
            if (only.isFile) only.name.substringBeforeLast('.') else only.name
        } else {
            main.nameWithoutExtension
        }
        val name = rawName.replace(Regex("[^A-Za-z0-9._-]"), "-").trim('-', '.', '_').ifEmpty { "prompt" }
        val title = main.readLines().firstOrNull { it.trimStart().startsWith("# ") }
            ?.removePrefix("# ")?.trim()?.takeIf { it.isNotEmpty() }
        val staging = File(opDir, "plugin-src")
        if (staging.exists()) staging.deleteRecursively()
        for (f in sorted) {
            val rel = f.relativeTo(extractDir).path
            val target = File(staging, rel)
            target.parentFile?.mkdirs()
            f.copyTo(target, overwrite = true)
        }
        Logx.i("提示词包解析完成：$name（${sorted.size} 个 Markdown 文件，${bytes / 1024} KB）")
        return PluginPkg(
            name = name,
            version = "—",
            kind = "prompt",
            title = title,
            description = null,
            enginesDsh = null,
            peers = LinkedHashMap(),
            bundlePatch = null,
            manifestText = "",
            stagingDir = staging,
            fileCount = count,
            totalBytes = bytes,
            promptFiles = rels
        )
    }

    private fun collectMarkdown(dir: File, depth: Int): List<File> = collectText(dir, depth, mdOnly = true)

    private fun collectText(dir: File, depth: Int, mdOnly: Boolean): List<File> {
        if (depth > 6) return emptyList()
        val out = ArrayList<File>()
        val children = dir.listFiles()?.sortedBy { it.name } ?: return out
        for (c in children) {
            if (c.name == "node_modules" || c.name == ".git" || c.name == "__MACOSX" || c.name == ".github") continue
            if (c.isDirectory) {
                out.addAll(collectText(c, depth + 1, mdOnly))
            } else if (c.length() > 0) {
                val name = c.name.lowercase()
                val ok = if (mdOnly) name.endsWith(".md") || name.endsWith(".markdown")
                else name.endsWith(".md") || name.endsWith(".markdown") ||
                    name.endsWith(".txt") || name.endsWith(".text") || name.endsWith(".prompt")
                if (ok && out.size < 80) out.add(c)
            }
        }
        return out
    }

    /** 解析失败时给出线索：顶层条目 + 扩展名统计。 */
    private fun describeTree(dir: File): String {
        val files = ArrayList<File>()
        fun walk(d: File, depth: Int) {
            if (depth > 3 || files.size > 400) return
            d.listFiles()?.forEach { c ->
                if (c.isDirectory) walk(c, depth + 1) else files.add(c)
            }
        }
        walk(dir, 0)
        if (files.isEmpty()) return "压缩包里没有文件"
        val exts = files.groupBy { it.extension.lowercase().ifEmpty { "(无扩展名)" } }
            .entries.sortedByDescending { it.value.size }.take(4)
            .joinToString("、") { "${it.key} ${it.value.size}" }
        val sample = files.take(3).joinToString("、") { it.name }
        return "共 ${files.size} 个文件，扩展名：$exts；例如：$sample"
    }

    /** 如果压缩包里套着压缩包，尽量自动解一层。 */
    private fun tryNestedZip(extractDir: File) {
        val zips = ArrayList<File>()
        fun walk(d: File, depth: Int) {
            if (depth > 2 || zips.size > 2) return
            d.listFiles()?.forEach { c ->
                if (c.isDirectory) walk(c, depth + 1)
                else if (c.name.lowercase().endsWith(".zip") && c.length() < 20L * 1024 * 1024) zips.add(c)
            }
        }
        walk(extractDir, 0)
        for (z in zips) {
            try {
                val dest = File(extractDir, "__nested_" + z.nameWithoutExtension)
                extractZip(z.inputStream(), dest)
                Logx.i("提示词包内套着压缩包，已自动解压：" + z.name)
            } catch (t: Throwable) {
                Logx.i("内层压缩包解压失败（${z.name}）：${t.message}")
            }
        }
    }

    private fun resetDir(dir: File) {
        if (dir.exists()) dir.deleteRecursively()
        dir.mkdirs()
    }

    private fun extractZip(input: InputStream, dest: File): Pair<Int, Long> {
        var count = 0
        var bytes = 0L
        val zis = ZipInputStream(input)
        try {
            while (true) {
                val entry = zis.nextEntry ?: break
                val raw = entry.name.replace('\\', '/')
                if (entry.isDirectory) { zis.closeEntry(); continue }
                val safe = sanitize(raw)
                if (safe == null) { zis.closeEntry(); continue }
                count++
                if (count > MAX_FILES) throw IllegalStateException("压缩包文件数量过多")
                val out = File(dest, safe)
                out.parentFile?.mkdirs()
                out.outputStream().use { o ->
                    val buf = ByteArray(65536)
                    while (true) {
                        val n = zis.read(buf)
                        if (n < 0) break
                        bytes += n
                        if (bytes > MAX_BYTES) throw IllegalStateException("压缩包解压后过大")
                        o.write(buf, 0, n)
                    }
                }
                zis.closeEntry()
            }
        } finally {
            try { zis.close() } catch (_: Exception) {}
        }
        return count to bytes
    }

    private fun sanitize(path: String): String? {
        val parts = path.split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty()) return null
        if (parts.any { it == ".." }) return null
        if (path.startsWith("/")) return null
        if (parts.firstOrNull() == "__MACOSX") return null
        return parts.joinToString("/")
    }

    private fun locateRoot(dir: File): File? {
        if (File(dir, "package.json").isFile) return dir
        val queue = ArrayDeque<Pair<File, Int>>()
        queue.add(dir to 0)
        while (queue.isNotEmpty()) {
            val (d, depth) = queue.removeFirst()
            if (depth >= 3) continue
            val children = d.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name } ?: continue
            for (child in children) {
                if (child.name == "node_modules") continue
                if (File(child, "package.json").isFile) return child
                queue.add(child to depth + 1)
            }
        }
        return null
    }

    private interface CopyState {
        fun onFile(size: Long)
    }

    private fun copyTree(dir: DocumentFile, dest: File, open: (Uri) -> InputStream?, state: CopyState) {
        dest.mkdirs()
        for (child in dir.listFiles()) {
            val name = child.name ?: continue
            if (name == "__MACOSX") continue
            val target = File(dest, name)
            if (!target.canonicalPath.startsWith(dest.canonicalPath + File.separator)) continue
            if (child.isDirectory) {
                copyTree(child, target, open, state)
            } else if (child.isFile) {
                state.onFile(child.length())
                child.uri.let { uri ->
                    val input = open(uri)
                    if (input == null) throw IllegalStateException("无法读取文件：$name")
                    input.use { i -> target.outputStream().use { o -> i.copyTo(o) } }
                }
            }
        }
    }
}
