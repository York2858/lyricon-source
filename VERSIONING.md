# 版本号管理规范（词幕 / lyricon-source）

本文回答三个问题：**什么时候升版本**、**升哪一位**、**AI/人具体怎么改**。

> 唯一版本源是根目录 `version.properties`。根 `build.gradle.kts` 读取后注入 `appVersionCode` / `appVersionName`，`app` 与 `lyricon` 模块共用；About 页显示、升级判断也都读它。

## 0. 三条硬规则

1. `versionCode` 只能递增，不能回退、不能复用；每次对外出包都必须 +1。
2. `versionName` 按 `MAJOR.MINOR.PATCH` 升级，预发布加 `.rc.N`。
3. 一次发版只升一次；同一次发版里的多个提交不要反复升。

## 1. 版本格式

应用版本采用 `MAJOR.MINOR.PATCH`，可带后缀：

| 组成 | 含义 | 示例 |
| --- | --- | --- |
| MAJOR | 主版本：不兼容变更 | `1.0.0` → `2.0.0` |
| MINOR | 次版本：向后兼容的新增功能 | `1.0.0` → `1.1.0` |
| PATCH | 修订版本：向后兼容的修复与打磨 | `1.1.0` → `1.1.1` |
| 后缀 | `rc.N` 表示第 N 个候选版本；正式版不带后缀 | `1.1.3.rc.1` |

`versionCode`（Android 内部版本号）与 `versionName` 分开维护：

- Android 的升级判定看 `versionCode`，不看 `versionName`；安装器/应用商店只有在 `versionCode` 更大时才视为升级，相同 `versionCode` 覆盖安装会被当作同一版本。
- 每次对外发版必须增加，只能递增，不能回退或复用；
- 不必与 `versionName` 的数字对应；
- 预发布（rc）同样占用 versionCode，正式版的 versionCode 必须大于它的所有 rc。

当前版本：以根目录 `version.properties` 为准（本文最后核对：`versionCode=64`、`versionName=1.1.3.rc.1`）。

## 2. 什么时候升哪一位

### MAJOR（X.0.0）—— 不兼容变更

满足任意一条即升 MAJOR：

- 删除、重命名或改变对外接口的语义（AIDL、Provider/Subscriber、广播/Intent 协议、公开 API）；
- 数据库、配置文件、缓存或歌词数据格式不兼容，旧数据不能直接继续使用；
- 用户必须重新授权、重新配对、重新登录，或旧版组件无法与新版共存；
- 提高最低系统版本、更换签名或包名、整体架构重写导致使用方式明显改变；
- 需要用户按迁移说明操作才能继续使用。

### MINOR（x.Y.0）—— 向后兼容的新增

- 新增用户可见功能：新页面、新工作流、新歌词源、新播放器/系统适配、新歌词格式支持；
- 新增设置项、开关、主题、语言；
- 对外 API 只增不删、不改变已有语义；
- 已有功能明显增强，但旧数据和旧用法仍然有效。

### PATCH（x.y.Z）—— 向后兼容的修复与打磨

- 修复崩溃、显示错误、时间轴偏差、兼容性问题；
- 性能、内存、耗电、启动速度优化；
- 文案、图标、间距、动画等视觉微调；
- 依赖升级、构建脚本调整、日志与诊断改进；
- 纯内部重构，对外行为不变。

### 判断顺序

1. 旧版本还能不能正常用？不能 → **MAJOR**。
2. 用户能否感知到「多了一个能力」？能 → **MINOR**。
3. 只是「原来的东西更好用了 / 不坏了」 → **PATCH**。
4. 仍然拿不准：只要包含新功能就按 **MINOR**；确定只有修复才用 **PATCH**。

### 不用升版本的情况

- 同一次发版里的多次提交：只升一次，不要每笔提交都改；
- 只改 CI、文档、注释、测试，且不影响安装包；
- 本机临时的构建配置、签名或导出路径调整；
- 只在本地 debug 调试、不对外分发。

## 3. 预发布（rc）

- 目标版本 `X.Y.Z` 的候选写作 `X.Y.Z.rc.N`；
- 候选阶段改了代码或修了问题：PATCH +1，rc 归 1（`1.1.3.rc.1` → `1.1.4.rc.1`），versionCode 照常 +1；
- 代码完全相同、只是重新打包（换签名/渠道/导出路径）：`rc.N` +1（`1.1.3.rc.1` → `1.1.3.rc.2`），versionCode 仍 +1；
- 验证通过后发布正式版：去掉 `.rc.N`（`1.1.4.rc.1` → `1.1.4`），versionCode 继续 +1；
- 已经作为正式版发布过的版本号，不要回退成 rc。

## 4. 本项目怎么改

### 应用版本

写在仓库根目录 `version.properties`：

```properties
# Application version; bump before every release build (see VERSIONING.md).
versionCode=64
versionName=1.1.3.rc.1
```

**推荐流程（AI 与人共用）**

1. 先读 `version.properties` 确认旧值，再用 `git log --oneline -5` / `git diff` 看本次改动。
2. 按第 2、3 节确定级别，计算新值：`versionCode` = 旧值 + 1；`versionName` 按级别升级。
3. 直接编辑 `version.properties`；不要改 `build.gradle.kts` 里的版本（它从 properties 读取）。
4. 构建 release，核对 `lyricon/build/outputs/apk/release/output-metadata.json` 中的 `versionCode` / `versionName`，以及 About 页显示。
5. 把 `version.properties` 与本次发版改动一起提交；一次发版只升一次。

**关于 Git 钩子**

`.githooks/pre-commit` 会调用 `scripts/bump-version.ps1`，但：

- 默认未启用；只有执行过 `git config core.hooksPath .githooks` 才会运行；
- 启用后，它会在**每次提交**都基于 HEAD 把 PATCH 和 versionCode 各 +1，并覆盖你手改的 MINOR/MAJOR；
- 因此推荐由 AI/人按上面的流程手动升；确实想让每笔提交都自动 +PATCH 时再启用：

  ```bash
  git config core.hooksPath .githooks
  ```

  手动升 MINOR/MAJOR 时用 `git commit --no-verify`。

### AI 代理执行规则（必须遵守）

- 任何「出正式包 / 给用户安装的测试包」之前，必须检查并按规则升级 `version.properties`。
- 只改文档、CI、注释、测试且不影响安装包时，不升版本；只在本地 debug 调试也不升。
- 不允许复用或回退 `versionCode`；不允许把已发布的 `versionName` 再用一次。
- 升级后必须在最终答复里写明：旧版本 → 新版本、升级级别、依据。
- 拿不准级别时：包含新功能按 MINOR，只有修复按 PATCH。

### 桥接 SDK 版本

`provider`、`subscriber`、`lyric:model` 发布到 Maven，版本与 App 版本独立，位于根 `build.gradle.kts`：

```kotlin
extra["providerSdkVersion"] = "0.1.80"
extra["subscriberSdkVersion"] = "0.1.80"
extra["lyricModelVersion"] = "0.1.80"
```

- 当前处于 0.x：不兼容的接口变更升 MINOR（`0.2.0`）；新增接口或修复升 PATCH（`0.1.81`）。
- 升到 1.0.0 之后，按本文第 2 节的 MAJOR / MINOR / PATCH 规则。
- 三者尽量同版本发布；只改其中一个时，在提交说明里注明原因。

### 辅助应用

`lyric:bridge:centralapp`、`lyric:bridge:localcentralapp`、`lyric:viewAppTest` 有各自的 versionCode / versionName，只在对外分发时才需要升。

## 5. 发版检查清单

- [ ] 读 `version.properties`，确认旧值；
- [ ] 按第 2、3 节确定升 MAJOR / MINOR / PATCH；
- [ ] `versionCode` +1，`versionName` 按规则更新；
- [ ] 桥接接口有变更时同步 SDK 版本；
- [ ] 构建 release，核对 `output-metadata.json` 与 About 页显示；
- [ ] 覆盖安装旧版，确认可升级、数据兼容；
- [ ] 提交 `version.properties`（一次发版只升一次）；
- [ ] 需要留档时打 tag `vX.Y.Z`（可选）。
