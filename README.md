# Freeze

> 一个 LSPosed 模块：勾选作用域后，被勾选的应用会认为自己的版本**已经是最新的**，于是不再提示更新、不再强制跳转更新页。

基于 LSPosed 的现代 Xposed API（`io.github.libxposed:api:102.0.0`）编写，纯 Java，无第三方运行时依赖。

---

## 功能

| 能力 | 说明 |
| --- | --- |
| 请求层改写 | 把请求头 / URL 参数里等于本机版本的版本号换成极大值，让**服务端自己**判定「已是最新」 |
| 版本号伪装 | 拦截 `PackageManager` 对**自身包名**的查询，把 `versionCode` / `versionName` 报告成极大值 |
| JSON 版本压制 | 拦截 `org.json` / Gson / fastjson(1、2) 的取值方法，把「比我新」的版本字段压回本机版本 |
| 零配置 | 没有开关和设置页，完全由 LSPosed 的「作用域」决定对哪些应用生效 |
| 日志可查 | 所有拦截行为都写入 LSPosed 日志，TAG 为 `Freeze` |

## 原理

应用的「检查更新」有四种常见写法，模块从三个位置分别拦截。

### 1）请求层：让服务端自己说「你已是最新」

```java
request.addHeader("version", BuildConfig.VERSION_NAME);   // 服务端据此判断要不要下发更新
```

hook `okhttp3.Request$Builder.header/addHeader` 与 `okhttp3.HttpUrl$Builder.addQueryParameter/setQueryParameter`：
参数名看起来是版本（`version`、`versionCode`、`app-version`、`clientVersion` …），
**并且值恰好等于本机版本**时，替换成 `999.999.999` / `999999999`。

这条规则是刻意保守的：`?version=2` 这种表示接口版本的参数，值不等于本机版本，因此原样放过。
服务端拿到「999.999.999」后自己就会判定客户端比最新版还新，客户端逻辑完全不用改，副作用最小。

### 2）系统层：让本地比较永远不成立

```java
PackageInfo info = pm.getPackageInfo(getPackageName(), 0);
if (serverLatest > info.versionCode) showUpdateDialog();
```

hook `android.app.ApplicationPackageManager` 中所有 `getPackageInfo*` / `getInstalledPackages*` 方法，
当返回的 `PackageInfo` 属于被作用域的包名时，把 `versionCode` 改成 `999999999`（原始版本号更大则改成
`Integer.MAX_VALUE`）、`versionName` 改成 `999.999.999`、`longVersionCode` 同步修改。

### 3）数据层：对付写死在代码里的版本号

把版本号编译进代码（`BuildConfig.VERSION_CODE`）再和服务器返回值比较的写法，常量已经被内联进字节码，
改不了。模块改为在**解析响应**时下手：hook 常见 JSON 库的取值方法，当 key 明确表示版本
（`versionCode`、`latest_version_code`、`versionName`、`latestVersion`、`version` 等），
且取到的值**比本机版本更新**时，返回本机版本。

只在「值比本机新」时才替换，因此配置项、接口版本号等无关字段不会被误伤。

## 安装

1. 从 [Releases](https://github.com/uuapi/freeze/releases) 下载 `freeze.apk`（或按下面的步骤自行构建）；
2. 安装到已 root 且装好 **LSPosed**（要求支持 Xposed API 101+，即 LSPosed 2.x）的设备；
3. 在 LSPosed 管理器中启用 **Freeze** 模块；
4. 进入模块的「作用域」，勾选需要屏蔽更新检测的应用；
5. 强制停止目标应用后重新打开（部分应用需要重启手机）。

卸载模块或取消勾选后，改动立即失效，应用恢复原始行为。

## 构建

需要 JDK 21 与 Android SDK（`compileSdk 37`）。

```bash
./gradlew :app:assembleRelease
# 产物：app/build/outputs/apk/release/app-release.apk
```

仓库自带 GitHub Actions 工作流（[.github/workflows/build.yml](.github/workflows/build.yml)）：
推送到 `main` 会自动构建，产物以 `freeze-apk` 的形式挂在 Actions 页面的 Artifacts 中；
推送 `v*` 标签则自动创建 Release 并附上 `freeze.apk`。

构建完成后工作流会自检 APK 内容（`META-INF/xposed/java_init.list`、`META-INF/xposed/module.prop`
以及 `classes.dex` 中的入口类），任何一项缺失都会让构建失败，避免发出装上去不生效的包。

> 默认 release 使用 debug 签名，方便直接安装测试；正式发布前请替换成自己的签名配置。

## 项目结构

```
app/src/main/
├── java/com/uuapi/freeze/
│   ├── ModuleMain.java          # 模块入口，实现 XposedModule
│   ├── RequestVersionHook.java  # 请求头 / URL 参数里的版本号改写
│   ├── PackageManagerHook.java  # 版本号伪装
│   ├── JsonVersionHook.java     # JSON 版本字段压制
│   ├── VersionRules.java        # 字段名匹配 + 版本号比较
│   ├── Target.java              # 被 hook 应用的状态（真实版本 / 伪装版本）
│   ├── Reflect.java             # 反射工具
│   ├── Logs.java                # 日志封装
│   ├── Config.java              # 常量开关
│   └── MainActivity.java        # 说明页
└── resources/META-INF/xposed/
    ├── java_init.list           # 现代 API 的入口声明
    └── module.prop              # minApiVersion / targetApiVersion
```

## 已知限制

- **服务端判定**：如果更新判断完全在服务端完成且不参考客户端上报的版本（直接下发「请升级」文案或下载链接），本地无法屏蔽。
- **签名 / 校验和比对**：应用把自身签名、文件校验和与服务器比对时，本模块无效；如果应用对请求整体签名（含版本参数），
  请求层改写会导致验签失败，此时把 `Config.REQUEST_REWRITE` 改为 `false` 重新编译。
- **应用商店**：Google Play、各家应用商店自己显示的「更新」按钮来自商店进程，不受本模块影响。
- **功能开关**：少数应用会把 `versionCode` 当功能开关用（如 `if (versionCode >= 500)`），伪装后可能出现显示异常；取消勾选即可恢复。
- **OEM 定制**：模块 hook 的是 AOSP 的 `ApplicationPackageManager`，极少数深度定制 ROM 若替换了该类，版本伪装可能不生效（请求层与数据层仍然有效）。
- **JSON 层风险**：把 `version` 这类通用字段纳入匹配是为了覆盖更多应用，个别应用若用它表示配置版本，可能被压回本机版本号；如需关闭，把 `Config.JSON_CLAMP` 改为 `false` 重新编译即可。

## 调试

```bash
adb logcat -s Freeze
```

正常日志形如：

```
I Freeze: preparing com.example.app
I Freeze: installed version is 1200 (1.2.0)
I Freeze: version spoof ready (7 PackageManager methods)
I Freeze: request version rewrite ready: okhttp3.Request$Builder (2 methods)
I Freeze: request version version: 1.2.0 -> 999.999.999
I Freeze: org.json clamp ready
I Freeze: gson clamp ready
```

## 免责声明

本项目仅供学习 Android 逆向与 Xposed 框架使用。请勿用于绕过付费、破解或任何违反应用服务条款的场景，
由此产生的一切后果由使用者自行承担。

## License

[MIT](LICENSE)
