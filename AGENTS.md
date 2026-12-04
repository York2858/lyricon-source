# AGENTS.md

## 版本号升级（出正式包前必做）

规则与 `VERSIONING.md` 一致；唯一版本源是根目录 `version.properties`。

1. 读 `version.properties` 当前值。
2. 定级别：不兼容 → MAJOR；新增用户可见功能 → MINOR；修复/优化/重构 → PATCH。
3. `versionCode` +1（只能递增，禁止复用/回退）。
4. `versionName`：PATCH 第三位 +1（保留 rc 后缀）；MINOR 第二位 +1、第三位归 0；MAJOR 第一位 +1、其余归 0；正式版去掉 `.rc.N`。
5. 构建后核对 `lyricon/build/outputs/apk/release/output-metadata.json` 与 About 页。
6. 一次发版只升一次，随发版提交 `version.properties`。

只在本地 debug 调试、只改文档/CI/注释时不升版本。Git 钩子默认未启用，不要假设 `core.hooksPath` 已配置。
