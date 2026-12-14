# DSHGO 插件安装器 · 项目交接说明

## 1.4.5 · DSH 0.3.0-rc.2（versionCode 27）
按手机 app-boot 返回的运行时版本登记豁免，已有精确豁免单独显示。安装前再次预检，成功检测到版本或不兼容状态变化时要求重新确认。尚未真机验证。


> 给接手这个项目的 AI / 开发者：读完这一份就能继续改，不用重新摸索。
> 最后更新：2026-12-14 · 当前版本 1.4.5（versionCode 27）

## 1. 这是什么

一个 Android App（原生 Kotlin + XML，不是 Compose），用来给手机上的 **dsh-Go**
（GitHub: `ccch1mneyyy/dsh-Go`）安装/卸载本地插件，功能对齐一个 Windows 版
「DSH 插件直接安装器」（PowerShell/WPF），并额外支持提示词包、多实例选择、启动修复。

包名：`com.dshgo.plugininstaller` · minSdk 26 · targetSdk 34 · compileSdk 34

## 1.1 1.4.3 变更（2026-12-06）

合并 2026-12-06 交接文档里与手机端相关的唯一一处缺口：**启用 bundle 时同步
`cordis.patch.yml` 的 `disabled`**。

- 背景：patch 条目里的 `disabled: true` 优先级高于 profile 的 `dsh.profile.bundles`。
  以前点「启用」只往 bundles 里加名字，用户看到「已启用」但插件实际没加载。
- 实现：`Installer.setBundleEnabled()` 在 `enabled = true` 后调用新增的
  `setPatchDisabled(env, profile, name, false, cacheDir)`；逐行匹配
  `- id: <name>` 块内的 `disabled: true|false` 并改值；保留原缩进与 CRLF；
  找不到同 id 块、或块内没有 `disabled:` 行时返回 false，**不新增条目**。
- 安装路径同样受益：`install()` 在插件被自动加入 bundles 后也会同步一次；未被自动启用时，
  提示改为「插件已安装但未启用」，不再说「重启后生效」。
- 不做的事：不改 patch 里的其它键；不写全新的 patch 条目；桌面端的 YAML 深合并补丁与
  本手机版无关（手机版不写 profile 的 `cordis.patch.yml`）。
- 版本 1.4.3 / versionCode 25；签名证书与 1.4.2 相同，可直接覆盖升级。
- 顺手补上文档里提到的签名便利项：`app/build.gradle.kts` 现在会读根目录
  `keystore.properties`（示例见 `keystore.properties.example`），存在时 `assembleRelease`
  直接产出已签名包；不存在时仍是未签名包，用 apksigner 手工签。

## 1.2 1.4.4 变更（2026-12-08）

修复一次真机安装失败（插件解析与 preflight 都通过，但 `dsh plugin add` 最后报
`EACCES: permission denied, open '/root/.dsh/profiles/web/package.json'`，并留下坏链接让下次启动起不来）。

- 根因：Android 应用进程默认 `umask 0077`，被 fork 的 proot/pnpm 继承；pnpm 按 `0666 & ~0077`
  把 `package.json`、`pnpm-lock.yaml` 建成 `0600`，紧随其后的读取就 EACCES。
- 修复点（4 处）：
  1. `MainActivity.onCreate` 第一行 `android.system.Os.umask(18)`（022）；
  2. `install.sh` 顶部 `umask 022`，复制后 `chmod -R a+rX`；
  3. `Installer.repairProfilePerms()`：profile 目录 `755`、清单/锁文件 `644`；CLI 失败后修权限并
     **重试一次**，成功路径也修一次；
  4. CLI 最终失败时删除本次留下的 `node_modules/<插件名>` 软链，避免下次启动 realpath 炸掉。
- 版本 1.4.4 / versionCode 26。

## 2. 交付物在哪

| 文件 | 用途 |
|---|---|
| `/sdcard/Download/DSH-Go/DSHGO-Plugin-Installer-1.4.4.apk` | 可直接安装（覆盖升级） |
| `/sdcard/Download/DSH-Go/DSHGO-Plugin-Installer-1.4.4-github.zip` | 可发 GitHub 的源码包（31 文件） |
| `/sdcard/Download/DSH-Go/dsh-go-plugin-installer.keystore` | 签名密钥（丢了就不能覆盖升级） |
| `/root/work/dshpi2/dsh-plugin-installer/` | 开发工程（可编译、含本机配置） |
| `/root/work/github-pkg/dshgo-plugin-installer/` | 干净发布副本（无本机路径/密钥） |

签名：alias `dsh-go-plugin-installer`，storepass/keypass 都是 `YOUR_PRIVATE_PASSWORD`，
证书 SHA-256 `fb2f738494b57642d5d559a16753bb159085b7c15950823edf7bcdf5cdd0b886`。

## 3. 目标环境（真机事实，必须记住）

- 设备：Xiaomi 2509FPN0BC / Android 16 (SDK 36) / arm64-v8a / **KernelSU**
- dsh-Go 包名：主力 `io.github.ccch1mneyyy.dsh_app`；用户另装了一个改包名的
  `io.github.ccch1mneyyy.dsh1_apq`（只聊天，不装插件）
- rootfs：`/data/user/0/<包名>/files/runtime/rootfs`
- 运行时标记：`<rootfs>/etc/dsh-app/runtime.json`（含 dshVersion/nodeVersion/pnpmVersion）
- `DSH_HOME=/root/.dsh`（这是 rootfs 内的路径；手机上访问要拼 rootfs 前缀）
- proot：`<apk安装路径>/lib/arm64/libproot.so`
- DSH 版本基线：`0.2.2-rc.1`，Node 24.22.1，pnpm 11.28.5

## 4. 项目结构

```
app/src/main/kotlin/com/dshgo/plugininstaller/
  MainActivity.kt      UI、按钮、对话框、线程调度（Executors + Handler）
  Env.kt               DshEnv/ProfileState/Instance 数据模型；EnvProbe.discover/readInstalledVersions
  RootShell.kt         su 执行封装（含模式记忆、超时、日志）
  PluginPkg.kt         zip/文件夹解析、插件识别（dshgo/bundle/prompt/npm）、兼容性预检模型
  Installer.kt         安装/卸载/直写安装/启动修复/强制清理/版本豁免/解除限制/重启
  PromptInstaller.kt   提示词包安装（写 AGENTS.md 受管区段或 skills/<名>/SKILL.md）
  Backups.kt           备份列表/说明/恢复/删除/只留 N 个
  Logx.kt              内存日志（400 行环形）
app/src/main/assets/
  scripts/discover.sh  环境探测（root 执行，输出 KEY=VALUE + @@CAND + @@FILE）
  scripts/install.sh   复制插件到本地目录 + 备份 profile 元数据
  scripts/remove.sh    清理本地插件副本
  preflight.mjs        调 dsh-app-boot 的 evaluatePluginCompatibility 做兼容性预检
```

## 5. 安装原理（三条路径，按顺序尝试）

1. **官方 CLI**：`proot ... /usr/local/bin/dsh plugin --profile <p> add <目录>`
2. **直写模式**（CLI 不可用时，模仿 Windows 版 fallback）：
   改 `profiles/<p>/package.json` 的 `dependencies`（`link:<目标目录>`）+ `dsh.profile.bundles`，
   再在 `node_modules/<name>` 放**真实目录副本**（不是软链，见坑 3）。
3. **安全模式**：UI 里的「安全模式：只用 DSH 官方命令安装」开关打开时，CLI 不可用就直接失败，绝不改配置。

插件复制位置：普通/Cordis → `$DSH_HOME/local-plugins/<名>-<版本>`；
dsh-go 原生插件 → `$DSH_HOME/dsh-go/plugins/<名>`。

写任何东西之前都会备份 profile 元数据到 `$DSH_HOME/plugin-installer-backups/<时间戳>/<profile>/`。

## 6. 提示词包（Prompt Pack）安装思路 —— 本项目最特别的一块

### 6.1 为什么需要这个模式

社区里 `gpt-instruct`、`codex-keysmith` 这类项目其实不是插件，而是「给 Codex CLI 换全局提示词」的部署器：
写 `~/.codex/config.toml` 的 `model_instructions_file`，keysmith 还会把 `hooks.json` 改名隔离。
dsh-Go 根本不读这些文件，所以原样丢进去 = 什么也不会发生。

DSH 里真正等价的机制只有两个（读 `@deepseek-ai/dsh-agent-instructions` 源码确认）：

| 机制 | 位置 | 加载方式 | 适合 |
|---|---|---|---|
| 全局指令 | `$DSH_HOME/AGENTS.md` | 每个新会话自动加载、热重载 | 人设、说话风格、通用规则 |
| 技能 | `$DSH_HOME/skills/<名>/SKILL.md` | 按需匹配后加载 | 特定任务流程、大段知识 |

所以「提示词包」模式的本质是：**把一堆 Markdown 映射到这两个位置之一**，并保证可卸载、可还原。

### 6.2 识别流程（PluginPkg.kt）

一个 zip / 文件夹进来后，按顺序判断：

1. `locateRoot()` 找到含 `package.json` 的目录 → 走普通插件（npm / bundle / dshgo）。
2. 找不到 package.json → 尝试提示词包：
   - `collectMarkdown(dir, depth)`：递归深度 ≤6，接受 `.md` / `.markdown`，跳过
     `node_modules`、`.git`、`__MACOSX`、`.github`，最多 80 个文件。
   - 还是空 → `tryNestedZip()`：自动解一层内层 zip（≤2 个、每个 <20MB）再扫。
     实测 gpt-instruct 的仓库主 zip 里套着 45 个 zip，每个内层 zip 只有一个 md。
   - 还是空 → 兜底接受 `.txt` / `.text` / `.prompt`。
   - 全空 → 报错并用 `describeTree()` 输出诊断（文件总数、扩展名统计、举例文件名），
     这样用户不会只看到一句「解析失败」。
3. 命名：zip 顶层只有一个目录就用目录名，否则用最大的 md 文件名；清洗非法字符；
   标题取正文第一个 `# ` 行。
4. 暂存：把所有 md 按大小降序复制到 `plugin-src/`，**第一个（最大的）作为主文件**。

### 6.3 只装主文件，不拼全文

提示词包里经常混着 README、CHANGELOG、测试集、示例对话。全拼进指令会严重污染行为，
所以 `PromptInstaller.readContent()` 只读 `promptFiles.first()`（最大的那个 md）。
想换主文件：改命名规则或打包时只保留一份 md。

### 6.4 两种写入方式

**模式 A：全局指令（默认，所有会话生效）**

写 `$DSH_HOME/AGENTS.md`，用注释标记包住，卸载只删这一段：

```
<!-- dsh-plugin-installer:prompt:<包名>:begin -->
<!-- <标题> -->
...提示词正文...
<!-- dsh-plugin-installer:prompt:<包名>:end -->
```

- 写之前先把原 `AGENTS.md` 备份到
  `$DSH_HOME/plugin-installer-backups/<时间戳>/prompts/AGENTS.md`。
- 同名包重复安装会先剥掉旧区段再追加（保证幂等，不会越装越长）。
- 写文件走 `RootShell.writeText()`（先写 App 缓存 → su cp → chmod 644），
  再 `chown appUid:appGid`，否则引擎读不了（坑 4）。
- 关键：**不能直接覆盖整个 AGENTS.md**。dsh-Go 自己也托管这个文件（GuestSetup.kt 带标记区块），
  所以只追加/删除自己的区段，用户原有内容和 dsh-Go 的区块都要保留。

**模式 B：技能（按需加载，不占每轮上下文）**

写 `$DSH_HOME/skills/<slug>/SKILL.md`：

```
---
name: <slug>
description: <标题，截断 140 字符>
---

...提示词正文...
```

- slug 由包名小写化、非字母数字换成 `-`、最多 48 字符。
- 适合长提示词、任务型流程；DSH 在需要时才把技能内容加入上下文。
- 卸载 = 整目录删除。

### 6.5 安装清单与卸载

- 两个模式都记录到 `$DSH_HOME/plugin-installer-prompts.json`（name/mode/title/slug/source），
  App 的「已安装 → 提示词包」列表就是读它。
- 卸载全局指令：用正则匹配 `begin...end` 之间内容（`(?s)` 非贪婪）整体删除，再写回并 chown；
  卸载技能：`rm -rf skills/<slug>`。
- 找不到区段时也当成功处理（用户可能手工删过），只是提示「未找到区段」。

### 6.6 预算与风险

- DSH 对指令有字节预算，超了会截断。正文超过 24,000 字符时安装步骤里会给出提醒，
  建议改用技能模式。
- 全局指令影响**所有会话**，包括别的项目；第三方提示词可能改变模型行为，装前该看一眼内容。
- 多个提示词包会按安装顺序叠加，后装的在后；冲突时自己调整顺序（卸载重装）。
- dsh-Go 升级/重建运行时时若整体重写 AGENTS.md，区段可能丢失 → 重新装一次即可（清单里有记录）。

### 6.7 排障关键词

- 成功：日志 `提示词包解析完成：<名>（N 个 Markdown 文件，X KB）`
- 失败：`没有找到 package.json，也没有找到提示词文件（.md/.txt）。共 N 个文件，扩展名：…`
  → 看扩展名统计：如果只有 `.zip`，说明套了两层以上（目前只解一层）；如果只有 `.json`，
  说明选错包了（比如 Codex 的配置仓库）。
- 写不进去：先看是不是 `mkdir: '/root': Read-only file system` → 忘了 `env.hostPath()`（坑 5）。

## 7. 构建与签名（本机可复现）

```bash
cd /root/work/dshpi2/dsh-plugin-installer
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-arm64 ./gradlew --offline assembleRelease
zipalign -f -p 4 app/build/outputs/apk/release/app-release-unsigned.apk /tmp/aligned.apk
apksigner sign --ks /sdcard/Download/DSH-Go/dsh-go-plugin-installer.keystore \
  --ks-key-alias dsh-go-plugin-installer \
  --ks-pass pass:YOUR_PRIVATE_PASSWORD --key-pass pass:YOUR_PRIVATE_PASSWORD \
  --out /tmp/DSHGO.apk /tmp/aligned.apk
cp /tmp/DSHGO.apk /sdcard/Download/DSH-Go/DSHGO-Plugin-Installer-<版本>.apk
```

环境要求：JDK **17**（系统默认是 21，必须显式指定）、Android SDK `/opt/android-sdk`、
`gradle.properties` 需 `android.aapt2FromMavenOverride=/opt/android-tools/aapt2`（arm64 构建必需）、
依赖必须 `--offline`（只有本地缓存可用，注意 coroutines/kotlin-stdlib 版本被 force 到缓存里的版本）。

发布源码包：把 `app/src` 同步到 `/root/work/github-pkg/dshgo-plugin-installer`，
改 `versionCode`/`versionName`，用 python zipfile 打包（本机没有 zip 命令），
并在干净副本补 `local.properties` + aapt2 override 跑一次 `assembleDebug` 验证。

## 8. 踩过的坑（改代码前必读）

1. **KernelSU 下普通 `su -c` 看不到 dsh-Go 私有目录**，必须 `su -M -c`（mount-master）。
   App 会记住第一次成功的 su 模式（SharedPreferences `root_mode`），探测顺序把它排最前。
   症状：`ERROR=no_rootfs` + `@@DIAG` 块。
2. **proot 直接执行会 `CANNOT LINK EXECUTABLE: library "libtalloc.so" not found`**：
   需要 `LD_LIBRARY_PATH=<lib 目录>`；更关键的是必须带 `PROOT_LOADER=<lib目录>/libproot-loader.so`，
   否则 guest 内所有动态链接程序 `execve` 报 ENOENT（`/usr/bin/env`、`/usr/bin/sh` 找不到）。
   还需要 `PROOT_TMP_DIR`、`PROOT_L2S_DIR=<rootfs>/root/.l2s`、`PROOT_NO_SECCOMP=1`。
   完整模板见 dsh-Go 源码 `runtime/lib/rtbuild.py` 的 `launch_template()`。
3. **`node_modules` 里的软链会让引擎崩溃**（dsh 0.2.2-rc.1 的 `linkedProfileRoots` 没有 try/catch）：
   `Error: EACCES: permission denied, realpath '.../node_modules/<插件>'` → 引擎 exit 1。
   所以 CLI 装完必须 `materializeEntry()` 把软链换成真实目录副本，并 `fixPerms()`（chown 到 App uid）。
4. **root 跑 CLI 会把 `$DSH_HOME` 里文件写成 root 属主**，引擎以 App uid 读不了 → EACCES。
   每次写操作后调用 `normalizeDshHome()`（chown/chmod，`.credentials.yaml` 保持 600）。
5. **rootfs 内路径不能直接在手机 shell 里用**：`/root/.dsh` 在手机上指向只读系统目录，
   会报 `mkdir: '/root': Read-only file system`。所有路径必须经 `env.hostPath()` 拼 rootfs 前缀。
6. **dsh-Go 安全模式会把 `cordis.patch.yml`、`.env` 改名成 `*.off-<时间>`**（SafeMode.kt 的 MOVABLE），
   高级卡片里的「恢复安全模式挪走的补丁」负责改回来。
7. **提示词包**：写 `$DSH_HOME/AGENTS.md` 的受管区段
   `<!-- dsh-plugin-installer:prompt:<名>:begin/end -->`；dsh-Go 自己也托管 AGENTS.md，
   改之前要备份。嵌套 zip（如 gpt-instruct 仓库）需要先解内层 `tryNestedZip()`。
8. **这些字符串不要改**（运行时标识，改了会破坏已装数据）：
   `/data/local/tmp/dsh-plugin-installer`、`dsh-plugin-installer:prompt`、
   `dsh-plugin-installer: [compat-gate]`、`plugin-installer-backups`。
9. **拆包/选包**：支持 zip、文件夹、扫描 `Download`；zip 内可能有多层目录，
   用 BFS 找含 `package.json` 的目录（深度 3），提示词包找 `.md`（深度 6，可兜底 .txt）。
10. **非插件拦截**：没有 `dshGo`、没有 `dsh.bundle.patch`、且不是 `@deepseek-ai/dsh*` 的包，
    会弹「这不是 DSH 插件」（默认取消），避免把 Wails/Electron 之类的源码误装。

## 9. 当前状态

已验证可用：环境探测、多实例选择、安装（CLI + 直写 + 安全模式）、卸载/强制清理、
启用/禁用 bundle、版本豁免（compatibility.json）、解除/还原版本限制、启动修复、
备份管理、提示词包安装/卸载、恢复安全模式文件、日志/诊断保存、重启 dsh-Go。

已知限制：
- 只在上述机型 + KernelSU 验证过；其他 Root 方案（Magisk/APatch）未测。
- 提示词包写 AGENTS.md 会受 DSH 指令字节预算限制，过长可能被截断。
- 解除版本限制是改 rootfs 里 `/opt/dsh/node_modules/@deepseek-ai/dsh-app-boot/lib/index.js`，
  DSH 升级后需要重新打补丁（App 会提示）。
- App 桌面显示名仍是「DSH 插件安装器」。

## 10. 可以继续做的事

- 应用显示名改成 DSHGO（`res/values/strings.xml` 的 `app_name`）
- GitHub Actions 里接入签名（用 secrets 存 keystore），发布 Release
- 多实例：包名完全不含 dsh 时目前只能手动填；可让用户从应用列表里选
- 给提示词包加「指令长度预算」提示（接近 dsh 预算时警告）
- 卸载时可选是否同时删除 `local-plugins/<名>-<版本>` 源目录

## 11. 回归验证清单（改完必跑）

1. 编译 + 签名 + `apksigner verify --print-certs` 确认证书 SHA-256 不变
2. 装到手机，刷新：能看到实例、版本号、profile、已装插件
3. 装一个正常插件 → 重启 → dsh-Go 能进入正常模式、插件在列表里
4. 卸载该插件 → 重启 → 正常
5. 故意装不兼容插件 → 弹出兼容性提示 → 允许后写入 compatibility.json
6. 「修复 dsh-Go 启动问题」在存在坏链接时能清掉并让引擎起来
7. 提示词包安装后 `$DSH_HOME/AGENTS.md` 出现受管区段，卸载后消失
8. 所有写操作后检查 `$DSH_HOME` 属主是 App uid（不是 root）
