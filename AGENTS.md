# AGENTS.md

## 版本号升级（出正式包前必做）

规则与 `VERSIONING.md` 一致；唯一版本源是根目录 `version.properties`。

1. 读 `version.properties` 当前值。
2. 定级别：不兼容 → MAJOR；新增用户可见功能 → MINOR；修复/优化/重构 → PATCH。
3. `versionCode` +1（只能递增，禁止复用/回退）。
4. `versionName`：PATCH 第三位 +1（保留 rc 后缀）；MINOR 第二位 +1、第三位归 0；MAJOR 第一位 +1、其余归 0；正式版去掉 `.rc.N`。
5. 构建后核对 `lyricon/build/outputs/apk/release/output-metadata.json` 与 About 页。
6. 一次发版只升一次，随发版提交 `version.properties`。

只在本地 debug 调试、只改文档/CI/注释时不升版本。提交前检查 `git config --get core.hooksPath` 和实际钩子，提交后核对版本，避免钩子覆盖手动定级。

## 与 Neutron Lyric Hook 一起出正式包

- 用户要求两个项目出正式包时，两个项目都必须升级。分别以上一次正式发行版本为基准，独立定级、独立递增，不要求两边版本号相同。
- Lyricon 使用本仓库的 `version.properties`。Neutron Lyric Hook 使用其仓库的 `app/build.gradle.kts`，遵循该仓库的 `AGENTS.md`。
- 出包前对照工作区、上次发版记录和已有 Release 产物。已为本次发版升过版本的项目直接沿用，构建失败、重签或重新导出都不再加一次。另一次正式发版即使只重新打包，也至少升 PATCH。
- 交付前逐个核对 APK 包名、版本名、版本码和签名，并列出两个 APK 的路径及各自版本。只发一个项目时不改另一个。
