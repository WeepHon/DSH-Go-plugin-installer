package com.dshgo.plugininstaller

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 把只有 Markdown、没有 package.json 的「提示词包」装进 dsh-Go：
 * - agents：写进 `$DSH_HOME/AGENTS.md` 的受管区段（全局指令，新会话自动加载）
 * - skill：写进 `$DSH_HOME/skills/<slug>/SKILL.md`（按需加载，不占每轮上下文）
 */
data class PromptEntry(
    val name: String,
    val mode: String,
    val title: String,
    val slug: String,
    val source: String
) {
    fun modeLabel(): String = if (mode == "skill") "技能（按需加载）" else "全局指令（所有会话）"
}

object PromptInstaller {
    private const val TRACKING = "plugin-installer-prompts.json"
    private const val MARK = "dsh-plugin-installer:prompt"

    private fun trackingHost(env: DshEnv): String = env.hostPath("${env.dshHome}/$TRACKING")
    private fun agentsHost(env: DshEnv): String = env.hostPath("${env.dshHome}/AGENTS.md")
    private fun skillHost(env: DshEnv, slug: String): String = env.hostPath("${env.dshHome}/skills/$slug")

    private fun begin(name: String) = "<!-- $MARK:$name:begin -->"
    private fun end(name: String) = "<!-- $MARK:$name:end -->"

    fun slugOf(raw: String): String {
        val s = raw.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
        return s.ifEmpty { "prompt-${System.currentTimeMillis() / 1000}" }.take(48)
    }

    fun list(env: DshEnv): List<PromptEntry> {
        val text = RootShell.readFile(trackingHost(env)) ?: return emptyList()
        if (text.isBlank()) return emptyList()
        val arr = try { JSONArray(text) } catch (e: Exception) { return emptyList() }
        val out = ArrayList<PromptEntry>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.optString("name", "").trim()
            if (name.isEmpty()) continue
            out.add(
                PromptEntry(
                    name = name,
                    mode = o.optString("mode", "agents"),
                    title = o.optString("title", ""),
                    slug = o.optString("slug", slugOf(name)),
                    source = o.optString("source", "")
                )
            )
        }
        return out
    }

    private fun save(env: DshEnv, entries: List<PromptEntry>, cacheDir: File): Boolean {
        val arr = JSONArray()
        for (e in entries) {
            arr.put(
                JSONObject()
                    .put("name", e.name)
                    .put("mode", e.mode)
                    .put("title", e.title)
                    .put("slug", e.slug)
                    .put("source", e.source)
            )
        }
        return RootShell.writeText(trackingHost(env), arr.toString(2), cacheDir)
    }

    /**
     * 只取主提示词文件（最大的 .md）写入。
     * 提示词包里常带 README / 测试集等 Markdown，全拼进去会污染指令。
     */
    private fun readContent(pkg: PluginPkg): String {
        val rel = pkg.promptFiles.firstOrNull() ?: return ""
        val f = File(pkg.stagingDir, rel)
        if (!f.isFile) return ""
        return f.readText().trim()
    }

    fun install(env: DshEnv, pkg: PluginPkg, mode: String, cacheDir: File): InstallResult {
        val steps = ArrayList<Step>()
        val content = readContent(pkg)
        if (content.isBlank()) {
            return InstallResult(false, steps, "提示词内容为空，已停止（未改动任何文件）")
        }
        val name = pkg.name
        val title = pkg.title?.takeIf { it.isNotBlank() } ?: name
        val ts = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())

        // 必须用 hostPath：命令是在宿主 shell 里跑的，$DSH_HOME 是 rootfs 内路径
        val backupDir = env.hostPath("${env.dshHome}/plugin-installer-backups/$ts/prompts")
        val backupOk = if (mode == "skill") {
            RootShell.mkdirp(backupDir).also {
                steps.add(Step("创建备份目录", it, backupDir))
            }
        } else {
            val r = RootShell.run(
                "mkdir -p " + RootShell.q(backupDir) +
                    " && { test -f " + RootShell.q(agentsHost(env)) +
                    " && cp -f " + RootShell.q(agentsHost(env)) + " " + RootShell.q("$backupDir/AGENTS.md") +
                    " || true; }"
            )
            steps.add(Step("备份 AGENTS.md", r.ok, "$backupDir/AGENTS.md"))
            r.ok
        }
        if (!backupOk) return InstallResult(false, steps, "备份失败，已停止（未改动任何文件）")

        if (content.length > 24_000) {
            steps.add(Step("体积提醒", true, "${content.length} 字符，较长；DSH 有指令预算，超出部分会被截断，建议改用技能模式"))
        }

        val entries = list(env).toMutableList()

        if (mode == "skill") {
            val slug = slugOf(name)
            val dir = skillHost(env, slug)
            RootShell.remove(dir)
            val desc = title.replace(Regex("\\s+"), " ").take(140)
            val body = buildString {
                append("---\n")
                append("name: ").append(slug).append('\n')
                append("description: ").append(desc).append('\n')
                append("---\n\n")
                append(content)
                append('\n')
            }
            val wrote = RootShell.writeText("$dir/SKILL.md", body, cacheDir)
            steps.add(Step("写入技能", wrote, if (wrote) "已写入 $dir/SKILL.md" else "写入失败"))
            if (!wrote) return InstallResult(false, steps, "写入技能失败")
            RootShell.run(
                "chown -R " + env.appUid + ":" + env.appGid + " " + RootShell.q(dir) +
                    " && chmod -R a+rX " + RootShell.q(dir)
            )
            steps.add(Step("修正目录权限", true, "属主 dsh-Go（uid=${env.appUid}）"))
            entries.removeAll { it.name == name }
            entries.add(PromptEntry(name, "skill", title, slug, pkg.promptFiles.joinToString(",")))
        } else {
            val current = RootShell.readFile(agentsHost(env)) ?: ""
            val stripped = removeBlock(current, name).trimEnd()
            val block = buildString {
                if (stripped.isNotEmpty()) {
                    append(stripped)
                    append("\n\n")
                }
                append(begin(name)).append('\n')
                append("<!-- ").append(title.replace("-->", "--")).append(" -->").append('\n')
                append(content).append('\n')
                append(end(name)).append('\n')
            }
            val wrote = RootShell.writeText(agentsHost(env), block, cacheDir)
            steps.add(Step("写入 AGENTS.md", wrote, "受管区段 [$name]，可随时在 App 里卸载"))
            if (!wrote) return InstallResult(false, steps, "写入 AGENTS.md 失败")
            RootShell.run(
                "chown " + env.appUid + ":" + env.appGid + " " + RootShell.q(agentsHost(env)) +
                    " && chmod 644 " + RootShell.q(agentsHost(env))
            )
            steps.add(Step("修正文件权限", true, "属主 dsh-Go（uid=${env.appUid}）"))
            entries.removeAll { it.name == name }
            entries.add(PromptEntry(name, "agents", title, slugOf(name), pkg.promptFiles.joinToString(",")))
        }

        val saved = save(env, entries, cacheDir)
        steps.add(Step("记录安装清单", saved, entries.size.toString() + " 条"))
        return InstallResult(true, steps, "提示词包已安装，重启 dsh-Go 或新开一个会话后生效。")
    }

    fun uninstall(env: DshEnv, name: String, cacheDir: File): InstallResult {
        val steps = ArrayList<Step>()
        val entries = list(env).toMutableList()
        val target = entries.firstOrNull { it.name == name }
            ?: return InstallResult(false, steps, "没有找到已安装的提示词包：$name")

        if (target.mode == "skill") {
            val dir = skillHost(env, target.slug)
            val removed = RootShell.remove(dir)
            steps.add(Step("删除技能目录", removed, dir))
        } else {
            val current = RootShell.readFile(agentsHost(env))
                ?: return InstallResult(false, steps, "读取 AGENTS.md 失败")
            val next = removeBlock(current, name)
            if (next == current) {
                steps.add(Step("删除 AGENTS.md 区段", true, "未找到区段（可能已手工删除）"))
            } else {
                val wrote = RootShell.writeText(agentsHost(env), next.trimEnd() + "\n", cacheDir)
                steps.add(Step("删除 AGENTS.md 区段", wrote, "[$name]"))
                if (!wrote) return InstallResult(false, steps, "写回 AGENTS.md 失败")
                RootShell.run(
                    "chown " + env.appUid + ":" + env.appGid + " " + RootShell.q(agentsHost(env)) +
                        " && chmod 644 " + RootShell.q(agentsHost(env))
                )
            }
        }
        entries.removeAll { it.name == name }
        save(env, entries, cacheDir)
        return InstallResult(true, steps, "已卸载提示词包 $name。")
    }

    private fun removeBlock(text: String, name: String): String {
        val b = Regex.escape(begin(name))
        val e = Regex.escape(end(name))
        val re = Regex("(?s)" + b + ".*?" + e + "\\n?")
        return re.replace(text, "")
    }
}
