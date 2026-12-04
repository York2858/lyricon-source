# CLAUDE.md

## 版本号升级（出正式包前必做）

版本规则详见 `VERSIONING.md`。唯一版本源是根目录 `version.properties`，不要改 `build.gradle.kts` 里的版本。

出正式包或对外测试包前：

1. 读取 `version.properties` 的 `versionCode` / `versionName`。
2. 判断级别：不兼容 → MAJOR；新增用户可见功能 → MINOR；修复/优化/重构 → PATCH。
3. `versionCode` 必须 +1，禁止回退或复用。
4. `versionName`：
   - PATCH：第三位 +1，保留 rc 后缀（`1.1.3.rc.1` → `1.1.4.rc.1`）；
   - MINOR：第二位 +1、第三位归 0（`1.1.3.rc.1` → `1.2.0.rc.1`）；
   - MAJOR：第一位 +1、其余归 0（`1.1.3.rc.1` → `2.0.0.rc.1`）；
   - 发正式版时去掉 `.rc.N`。
5. 构建后核对 `lyricon/build/outputs/apk/release/output-metadata.json` 与 About 页显示的版本。
6. 把 `version.properties` 与本次发版一起提交；一次发版只升一次。

不要：只在本地 debug 调试、只改文档/CI/注释时升版本；不要假设 Git 钩子已启用（`core.hooksPath` 默认未配置）。
