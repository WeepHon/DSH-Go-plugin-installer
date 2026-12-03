# DSHGO 插件安装器（dshgo-plugin-installer）

在手机上给 [dsh-Go](https://github.com/ccch1mneyyy/dsh-Go) 安装本地 DSH 插件，不用连电脑、不用命令行。

dsh-Go 是运行在 Android 上的 DeepSeek Harness 客户端，插件装在它的私有目录里（proot 内的 `$DSH_HOME`）。
本工具用 Root 进入该目录，调用 DSH 官方的 `dsh plugin` 命令完成安装，并提供状态查看、卸载、版本豁免、启动修复等功能。

> 需要 **Root**（KernelSU / Magisk / APatch 均可）。没有 Root 读不到 dsh-Go 的私有目录，本工具无法工作。

## 功能

- **环境检测**：自动定位 dsh-Go 的 rootfs、proot、`DSH_HOME`、profile 列表和 DSH 版本
- **多实例选择**：手机里装了多个 dsh-Go（改包名共存）时，列出所有实例（包名 / 运行状态 / 端口），点一下选定目标，之后安装、卸载、重启都只作用于它；列表里没有时还能手动填包名
- **三种选包方式**：系统文件选择器选 zip、选已解压的文件夹、扫描 `Download` 目录里的 zip
- **三类包自动识别**：
  - Cordis 插件（`dsh.bundle.patch`）
  - dsh-go 原生插件（`dshGo` 清单）
  - 提示词包（只有 `.md`，没有 `package.json`）
- **非插件拦截**：既没有 bundle 补丁也没有 `dshGo` 清单的 npm 包会提示「这不是 DSH 插件」，默认不允许安装
- **兼容性预检**：安装前调用 `evaluatePluginCompatibility()` 判断 `engines.dsh` 是否满足，可选择继续
- **安装**：复制到 `$DSH_HOME/local-plugins/<名>-<版本>`（dsh-go 原生插件放 `dsh-go/plugins/<名>`）→ 调用官方 CLI
- **安装后加固**：把 `node_modules` 里的软链换成真实目录、修正属主（见下）
- **提示词包安装**：写进 `$DSH_HOME/AGENTS.md` 的受管区段（全局指令），或做成 `skills/<名>/SKILL.md`（按需加载）；只取包内最大的 `.md`，支持一键卸载
- **已安装列表**：显示版本，可启用/禁用 bundle、卸载插件和提示词包
- **版本豁免**：对不兼容插件写 `compatibility.json`
- **解除/还原版本限制（高级）**：直接给 DSH 的兼容性判定函数打补丁，可逐字节还原
- **启动修复**：清理失效的依赖条目、bundles 残留、`node_modules` 孤儿条目、坏软链
- **强制清理**：按插件名彻底清掉所有 profile 里的残留
- **配置备份与恢复**：每次写入前自动快照
- **恢复安全模式挪走的文件**：dsh-Go 进安全模式会把 `cordis.patch.yml`、`.env` 改名成 `*.off-*`，这里能改回去
- **探测加速**：记住上次成功的 `su` 模式（KernelSU 下普通 `su` 看不到应用私有目录，需要 `su -M`），下次优先使用
- **日志**：内存日志，可复制、保存为文件；探测类预期失败不再刷屏

## 截图

> 待补充。欢迎 PR 截图到 `docs/`。

## 安装

1. 从 [Releases](../../releases) 下载 APK；
2. 授予 Root（首次操作时系统会弹授权）；
3. 打开 App → 刷新环境 → 选择插件 zip → 选中 profile → 安装。

> APK 由发布者自己的 keystore 签名。自行编译的包签名不同，不能覆盖安装官方包。

## 构建

需要 JDK 17、Android SDK（`platforms;android-34`、`build-tools;34.0.0`）。

```bash
chmod +x gradlew
./gradlew assembleRelease

zipalign -f -p 4 app/build/outputs/apk/release/app-release-unsigned.apk aligned.apk
apksigner sign --ks your.keystore --ks-key-alias your_key \
  --ks-pass pass:你的密码 --key-pass pass:你的密码 \
  --out DSH-Plugin-Installer.apk aligned.apk
```

`local.properties`（`sdk.dir=...`）由 Android Studio 自动生成，不要提交。

在 arm64 Linux（Termux + proot、部分云环境）上构建时，官方 `aapt2` 可能没有对应架构的二进制。
在 `~/.gradle/gradle.properties`（不要写进仓库）里指向可用的 aapt2 即可：

```properties
android.aapt2FromMavenOverride=/path/to/aapt2
```

## 实现里踩过的坑（改代码前建议读）

1. **proot 需要 `PROOT_LOADER`**
   dsh-Go 自带的 `libproot.so` 不是直接执行就能用的：要设 `LD_LIBRARY_PATH`（找 `libtalloc.so`）、
   `PROOT_LOADER=<lib>/libproot-loader.so`、`PROOT_L2S_DIR`、`PROOT_TMP_DIR`。
   缺 `PROOT_LOADER` 时 guest 里所有动态链接程序 `execve` 都返回 ENOENT，报错看起来像“程序不存在”。

2. **`node_modules` 里的软链会让引擎崩**
   `dsh plugin add <本地目录>` 会产生 `link:` 依赖，node_modules 里是一个软链。
   dsh 0.2.2-rc.1 启动时对 profile 里的每个依赖做 `realpath()`（`linkedProfileRoots()`，没有 try/catch），
   proot 下这个 realpath 会 EACCES，直接把整个引擎带崩：
   `Error: EACCES: permission denied, realpath '.../node_modules/<name>'`。
   所以安装完成后 `Installer.materializeEntry()` 会把软链换成真实目录副本（`package.json` 里的声明不动）。

3. **属主要还给 dsh-Go**
   以 root 跑 CLI 会写出 root 属主的文件，引擎以 App 自己的 uid 跑，读不了就 EACCES。
   安装、卸载、改配置之后都要 `normalizeDshHome()`：`chown -R <appUid> "$DSH_HOME"` + `chmod -R a+rX`。

4. **KernelSU 需要 mount-master**
   普通 `su -c` 处在受限的 mount namespace 里，看不到 dsh-Go 的私有目录（表现为探测失败）。
   `su -M -c` 可以。安装器探测成功后会记住这个模式，后续命令沿用。

5. **安全模式会改文件名**
   引擎连续崩溃后 dsh-Go 会把 `$DSH_HOME/cordis.patch.yml`、`$DSH_HOME/.env`、`/root/.env`
   改名成 `*.off-<时间>` 挪走，退出安全模式后不会自动还原，全局补丁（比如 MCP 注册）就这样“消失”。
   App 里「恢复安全模式挪走的补丁」就是把它们改回原名。

6. **提示词包不要整包拼进 AGENTS.md**
   这类包通常一个提示词 md 加一堆 README / 测试集。全部拼进去会污染指令、也吃光指令预算，
   所以只写最大的那个 `.md`，并且用 `<!-- dsh-plugin-installer:prompt:<名>:begin/end -->` 包住，卸载时只删这一段。

## 权限与风险

- 需要 Root 才能读写 dsh-Go 私有目录；文件操作都在 `$DSH_HOME` 与运行时目录内。
- 任何写入前都会把 profile 元数据备份到 `$DSH_HOME/plugin-installer-backups/<时间>/`。
- 装错东西导致引擎起不来时，用 App 内的「修复 dsh-Go 启动问题」「强制清理插件」「恢复最近一次配置备份」即可恢复；
  这些功能不依赖引擎，安全模式下也能用。
- 提示词包会改动 `AGENTS.md`，影响**所有会话**；第三方提示词可能改变模型行为，请自行判断。
- 不联网上传任何数据；「引擎运行中」的检测只是本地 TCP 探测（默认 3080，多实例时从启动参数读取实际端口）。

## 兼容性

- 测试环境：Xiaomi 2509FPN0BC / Android 16 (SDK 36) / arm64-v8a / KernelSU，
  dsh-Go 1.0.14，DSH 0.2.2-rc.1，Node 24.22.1。
- 其他机型、其他 Root 方案、其他 DSH 版本未验证，欢迎开 issue 反馈。

## 协议

MIT，见 [LICENSE](LICENSE)。仅供学习与自用，使用风险自负。
