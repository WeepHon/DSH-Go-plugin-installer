package com.dshgo.plugininstaller

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 备份管理：列出 $DSH_HOME/plugin-installer-backups/ 下的所有快照，
 * 说明「恢复这份备份会发生什么」，并支持恢复 / 删除 / 只保留最近若干个。
 *
 * 目录结构（三种都是同一层，靠文件名区分）：
 *   <时间戳>/<profile>/package.json ...     安装、卸载、改配置前的 profile 快照
 *   <时间戳>/prompts/AGENTS.md              写提示词前的 AGENTS.md 快照
 *   unlock-<时间戳>/index.js.orig           改 DSH 启动模块前的原文件
 */
object Backups {

    private const val DIR = "plugin-installer-backups"

    data class Info(
        val id: String,
        val kind: String,             // profile | prompts | unlock | mixed
        val profiles: List<String>,
        val files: List<String>,
        val bytes: Long
    )

    fun kindLabel(kind: String): String = when (kind) {
        "unlock" -> "版本限制补丁的原文件"
        "prompts" -> "提示词备份（AGENTS.md）"
        "mixed" -> "配置 + 提示词"
        else -> "配置备份"
    }

    fun list(env: DshEnv): List<Info> {
        val root = env.hostPath("${env.dshHome}/$DIR")
        val ids = RootShell.run("ls -1 " + RootShell.q(root) + " 2>/dev/null; true", 20_000)
            .out.split('\n').map { it.trim() }.filter { it.isNotEmpty() && !it.contains(' ') }
        val out = ArrayList<Info>()
        for (id in ids.sortedDescending()) {
            val dir = "$root/$id"
            val files = RootShell.run("find " + RootShell.q(dir) + " -maxdepth 2 -type f 2>/dev/null", 30_000)
                .out.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
                .map { it.removePrefix(dir).trimStart('/') }
            if (files.isEmpty()) continue
            val kb = RootShell.run("du -sk " + RootShell.q(dir) + " 2>/dev/null | cut -f1", 20_000)
                .out.trim().toLongOrNull() ?: 0L
            val profiles = files.mapNotNull { f ->
                if (f.count { it == '/' } == 1 && f != "prompts/AGENTS.md") f.substringBeforeLast('/') else null
            }.distinct()
            val hasPrompt = files.any { it.endsWith("prompts/AGENTS.md") }
            val hasUnlock = files.any { it.endsWith("index.js.orig") }
            val kind = when {
                hasUnlock -> "unlock"
                hasPrompt && profiles.isEmpty() -> "prompts"
                hasPrompt -> "mixed"
                else -> "profile"
            }
            out.add(Info(id, kind, profiles, files, kb * 1024))
        }
        return out
    }

    fun timeOf(id: String): String {
        val m = Regex("(\\d{4})(\\d{2})(\\d{2})-(\\d{2})(\\d{2})(\\d{2})").find(id) ?: return id
        val g = m.groupValues
        return "${g[1]}-${g[2]}-${g[3]} ${g[4]}:${g[5]}:${g[6]}"
    }

    /** 给用户看的说明：恢复这份备份到底会做什么、有什么风险。 */
    fun describe(env: DshEnv, info: Info): String {
        val sb = StringBuilder()
        sb.append("时间：").append(timeOf(info.id)).append('\n')
        sb.append("类型：").append(kindLabel(info.kind)).append('\n')
        sb.append("大小：").append(info.bytes / 1024).append(" KB，").append(info.files.size).append(" 个文件\n")
        if (info.profiles.isNotEmpty()) sb.append("包含配置：").append(info.profiles.joinToString("、")).append('\n')
        sb.append('\n')
        when (info.kind) {
            "unlock" -> sb.append(
                "恢复后会怎样：\n" +
                    "1. 把 DSH 启动模块里的兼容性判定换回官方原文件（补丁失效）；\n" +
                    "2. 换回前会做 node 语法自检，失败自动回滚；\n" +
                    "3. 重启 dsh-Go 后，不兼容插件会被按官方规则停用。"
            )
            "prompts" -> sb.append(
                "恢复后会怎样：\n" +
                    "1. 用这份备份整体覆盖 \$DSH_HOME/AGENTS.md；\n" +
                    "2. 备份之后写入的其它提示词区段会一起丢掉（需要重新装）；\n" +
                    "3. 对所有会话生效，新开会话即可看到。"
            )
            else -> {
                sb.append(
                    "恢复后会怎样：\n" +
                        "1. 把下列 profile 的配置文件覆盖回这个时间点的内容："
                ).append(info.profiles.joinToString("、").ifEmpty { "（无）" }).append('\n')
                sb.append("2. node_modules 里已安装的插件目录不会动 —— 如果备份之后装过/卸过插件，")
                    .append("会出现「package.json 里声明了但目录不存在」的情况，可能让 dsh-Go 起不来。\n")
                sb.append("   恢复后建议点一次「修复 dsh-Go 启动问题」再启动。\n")
                sb.append("3. 当前配置会先自动备份一份，恢复错了还能再换回来。\n")
                sb.append("4. 重启 dsh-Go 后生效。")
            }
        }
        return sb.toString()
    }

    fun restore(env: DshEnv, info: Info, profile: String, cacheDir: File): InstallResult {
        val steps = ArrayList<Step>()
        val root = env.hostPath("${env.dshHome}/$DIR/${info.id}")
        if (!RootShell.exists(root)) return InstallResult(false, steps, "备份目录不存在（可能已被删除）")

        if (info.kind == "unlock" || info.kind == "mixed") {
            val orig = "$root/index.js.orig"
            if (RootShell.exists(orig)) {
                val target = env.hostPath(Installer.BOOT_INDEX)
                RootShell.run("cp -f " + RootShell.q(orig) + " " + RootShell.q(target), 30_000)
                RootShell.run(
                    "chown " + env.appUid + ":" + env.appGid + " " + RootShell.q(target) +
                        "; chmod 644 " + RootShell.q(target) + "; true", 30_000)
                steps.add(Step("还原 DSH 兼容性判定", true, "来自 ${info.id}/index.js.orig"))
            }
        }

        if (info.kind == "prompts" || info.kind == "mixed") {
            val src = "$root/prompts/AGENTS.md"
            if (RootShell.exists(src)) {
                val target = env.hostPath("${env.dshHome}/AGENTS.md")
                RootShell.run("cp -f " + RootShell.q(src) + " " + RootShell.q(target), 30_000)
                RootShell.run(
                    "chown " + env.appUid + ":" + env.appGid + " " + RootShell.q(target) +
                        "; chmod 644 " + RootShell.q(target) + "; true", 30_000)
                steps.add(Step("恢复 AGENTS.md", true, "来自 ${info.id}/prompts/AGENTS.md"))
            }
        }

        val targets = info.profiles.ifEmpty { listOf(profile).filter { it.isNotEmpty() } }
        for (prof in targets) {
            val dir = "$root/$prof"
            if (!RootShell.exists("$dir/package.json")) continue
            // 覆盖前把当前状态再备份一次，避免恢复错了回不去
            Installer.backupProfile(env, prof)
            val dst = env.hostPath("${env.dshHome}/profiles/$prof")
            RootShell.run("mkdir -p " + RootShell.q(dst), 20_000)
            for (f in info.files.filter { it.startsWith("$prof/") }.map { it.substringAfter('/') }) {
                RootShell.run(
                    "cp -f " + RootShell.q("$dir/$f") + " " + RootShell.q("$dst/$f") +
                        " 2>/dev/null; true", 20_000)
            }
            RootShell.run(
                "chown -R " + env.appUid + ":" + env.appGid + " " + RootShell.q(dst) +
                    "; chmod -R a+rX " + RootShell.q(dst) + "; true", 60_000)
            steps.add(Step("恢复 profile 配置", true, prof))
        }

        if (steps.isEmpty()) return InstallResult(false, steps, "这份备份里没有可恢复的内容")
        Installer.normalizeDshHome(env)
        if (targets.isNotEmpty()) {
            val broken = try { Installer.findBroken(env) } catch (ex: Exception) { emptyList() }
            if (broken.isNotEmpty()) {
                steps.add(Step("发现失效插件链接", false, broken.joinToString("；") + " —— 建议用「修复 dsh-Go 启动问题」清理"))
            }
        }
        return InstallResult(true, steps, "已从 ${info.id} 恢复。重启 dsh-Go 后生效。")
    }

    fun delete(env: DshEnv, info: Info): Boolean {
        val dir = env.hostPath("${env.dshHome}/$DIR/${info.id}")
        return RootShell.remove(dir)
    }

    /** 只保留最近 keep 个备份，删除更早的。返回删除个数。 */
    fun prune(env: DshEnv, keep: Int): Int {
        val all = list(env).filter { it.id.matches(Regex("(unlock-)?\\d{8}-\\d{6}")) }
        if (all.size <= keep) return 0
        var n = 0
        for (info in all.drop(keep)) {
            if (delete(env, info)) n++
        }
        return n
    }
}
