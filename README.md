# Freeze

> 一个 LSPosed 模块：勾选作用域后，被勾选的应用会认为自己的版本**已经是最新的**，于是不再提示更新、不再强制跳转更新页。

基于 LSPosed 的现代 Xposed API（`io.github.libxposed:api:102.0.0`）编写，纯 Java，无第三方运行时依赖。

---

## 功能

| 能力 | 说明 |
| --- | --- |
| 请求层改写 | 把请求头 / URL 参数里等于本机版本的版本号换成极大值，让**服务端自己**判定「已是最新」 |
| 请求体改写 | 在 JSON 请求体发出去之前，把其中的本机版本号换成极大值 |
| 版本号伪装 | 拦截 `PackageManager` 对**自身包名**的查询，把 `versionCode` / `versionName` 报告成极大值 |
| 响应体压制 | 在 JSON 解析**之前**改写响应文本，覆盖 `Gson.fromJson` / `parseObject` 这类反射绑定字段的写法 |
| JSON 版本压制 | 拦截 `org.json` / Gson / fastjson(1、2) 的取值方法，把「比我新」的版本字段压回本机版本 |
| 跳转拦截 | 丢弃 `market://details?id=<自己>`、`play.google.com/...?id=<自己>` 这类「强制跳商店」的 Intent |
| 弹窗消解 | 前几层都没拦住、应用仍然弹出的**强制更新弹窗**（没有「稍后 / 取消」这类退路）直接关掉 |
| 零配置 | 作用域由 LSPosed 决定；各层拦截各有开关，可在模块界面里随时关掉，不用重新编译 |
| 状态可查 | 拦截记录回传到模块应用；每个应用上方还显示「N/8 层就绪 · 命中 M 次 · 缺失层」，不用 `adb logcat` 也能判断能不能救 |

## 原理

应用的「检查更新」有七种常见写法，模块从七个位置分别拦截。

### 1）请求层：让服务端自己说「你已是最新」

```java
request.addHeader("version", BuildConfig.VERSION_NAME);   // 服务端据此判断要不要下发更新
```

hook `okhttp3.Request$Builder.header/addHeader` 与 `okhttp3.HttpUrl$Builder.addQueryParameter/setQueryParameter`：
参数名看起来是版本（`version`、`versionCode`、`app-version`、`clientVersion` …），
**并且值恰好等于本机版本**时，替换成 `999.999.999` / `999999999`。

这条规则是刻意保守的：`?version=2` 这种表示接口版本的参数，值不等于本机版本，因此原样放过。
服务端拿到「999.999.999」后自己就会判定客户端比最新版还新，客户端逻辑完全不用改，副作用最小。

参数名按**词**匹配，因此 `X-Client-Version-Code`、`X-App-Version` 这类带厂商前缀的头同样能识别；
但含 `api` / `sdk` / `schema` / `protocol` / `min` / `max` / `target` 等词的参数会被排除
（`api_version`、`minVersion` 改写后会变成"声称自己支持更高版本"，风险大于收益）。

`User-Agent` 单独处理：它把版本**嵌在字符串里**（`MyApp/1.2.0 (Linux; Android 14)`），
精确匹配永远不会命中。模块只替换以 `/` 开头、且后面紧跟分隔符的那一段，因此
`MyApp/1.2.0-beta` 这种带后缀的写法不会被改坏。

用 `HttpURLConnection` 的应用同样覆盖：请求头走 `URLConnection.setRequestProperty` / `addRequestProperty`，
**响应体**也在覆盖范围内。这里有个坑值得记一笔：`HttpURLConnection.getInputStream()` 是**抽象方法**，
真实实现在 `com.android.okhttp.internal.huc.HttpURLConnectionImpl` 这类内部类里，hook 基类永远不会被调用到。
所以模块改在 `URL.openConnection()` 时拿到**真实实现类**再挂 hook —— 不写死内部类名，平台换实现也不失效。

**Cronet**（Chromium 网络栈，大厂应用常用）也覆盖，而且用的是同一种「运行时解析」的思路：
Cronet 的 `UrlRequest$Builder`、`UrlRequest`、`UrlRequest$Callback` 全是抽象类，真实实现在
`org.chromium.net.impl` 下、且不同版本会改名，所以 hook 抽象声明永远不会触发。模块改为 hook
**抽象 builder 的构造函数**（每个子类都会 `super()`，这是真实可被拦截的方法），从中拿到具体的
builder 类，再顺着 `addHeader` → `build()` 返回的 `UrlRequest` → `start(callback, ...)` 的参数
一路挂到**应用自己的 Callback 子类**上。任何一步在某个 Cronet 版本里不存在，链路就停在那里，
其余层照常工作。

**WebView 的入口 URL** 也算请求：不少 App 的更新判断完全在 H5 页面里，版本是随 URL 传给页面的
（`https://host/update?version=1.2.0`）或放在 `loadUrl(url, headers)` 的附加头里。模块 hook
`WebView.loadUrl(String)` 与带 `Map` 的重载，只改查询串里「名字像版本、值恰好等于本机版本」的那一段，
scheme / host / path / fragment 原样保留；注入脚本、拦截资源一概不做——页面内部自己发的 XHR
不在覆盖范围内（见「已知限制」）。

### 2）请求体层：请求头拦不到的那一半

越来越多的应用不再把版本放在 header，而是 POST 一个 JSON 体：

```json
{"versionCode": 1200, "channel": "beta", "device": "..."}
```

这种请求在旧版本里是漏的——header 改得再干净，服务端从 body 里读到的仍是真实版本。模块 hook
`okhttp3.RequestBody.create(MediaType, String)`（OkHttp 3/4 都是这个签名，`String.toRequestBody()`
扩展也走它），在**发出之前**用 `JsonClamp.raise` 改写 body 文本。

方向和响应体层相反：响应体是「比我新就压低」，请求体是「**恰好等于本机版本**就抬高」。
这条同样保守——`{"version":2}` 表示接口版本，不等于本机版本，原样放过。

表单形式的请求同样覆盖，它们走的是另外两个入口，值都是未经编码的原始字符串：

| 入口 | 覆盖的写法 |
| --- | --- |
| `FormBody$Builder.add(name, value)` | `application/x-www-form-urlencoded`，即 `version=1.2.0` 这类表单字段 |
| `MultipartBody$Builder.addFormDataPart(name, value)` | multipart 表单里的纯文本字段（带文件的那条重载不动） |

两个入口复用**请求头那套规则**（`RewriteRules.rewriteRequest`）：字段名要像版本、值要恰好等于本机版本，
`api_version` / `minVersion` 这类约束字段依旧排除。因此 `version=2` 这种接口版本表单不会被改坏。

`HttpURLConnection` 的请求体一直是刻意留空的一块：它直接写进 `getOutputStream()`，要改就得缓冲整个上传，
风险大于收益。现在用**有界缓冲**补上了：最多持有 64 KiB，`close()` 时按同样的「恰好等于本机版本」规则改写；
一旦超过 64 KiB，已缓冲的部分原样写出，其后的每一次 `write` 都直接透传、不再拦截。所以大文件上传只多一次
有上限的内存拷贝，不会被整个读进内存。非 UTF-8（或已压缩）的请求体一律原样发送，绝不破坏上传内容。

### 3）系统层：让本地比较永远不成立
```java
PackageInfo info = pm.getPackageInfo(getPackageName(), 0);
if (serverLatest > info.versionCode) showUpdateDialog();
```

hook `android.app.ApplicationPackageManager` 中所有 `getPackageInfo*` / `getInstalledPackages*` 方法，
当返回的 `PackageInfo` 属于被作用域的包名时，把 `versionCode` 改成 `999999999`（原始版本号更大则改成
`Integer.MAX_VALUE`）、`versionName` 改成 `999.999.999`、`longVersionCode` 同步修改。
`versionName` 的伪装可以在模块应用里关掉（「伪装 versionName」开关），只伪装 `versionCode`。

### 4）数据层：对付写死在代码里的版本号

把版本号编译进代码（`BuildConfig.VERSION_CODE`）再和服务器返回值比较的写法，常量已经被内联进字节码，
改不了。模块改为在**解析响应**时下手：hook 常见 JSON 库的取值方法，当 key 明确表示版本
（`versionCode`、`latest_version_code`、`versionName`、`latestVersion`、`version` 等），
且取到的值**比本机版本更新**时，返回本机版本。

只在「值比本机新」时才替换，因此配置项、接口版本号等无关字段不会被误伤。

### 5）响应体层：在解析之前改文本

上一层的局限很明显：`new Gson().fromJson(json, Bean.class)`、`JSON.parseObject(json, Bean.class)`
是反射绑定字段，根本不经过任何 getter，拦不住；Moshi、kotlinx.serialization 同理。

但它们读的是**同一份响应文本**。模块改为 hook `okhttp3.ResponseBody` 的三个读取入口：

| 方法 | 覆盖的调用方 |
| --- | --- |
| `string()` | 手写解析、`JSONObject(text)`、`JSON.parseObject(text)` |
| `bytes()` | 先取字节再解码的写法 |
| `charStream()` | **Retrofit 的各个 Converter**（`GsonConverterFactory` 等） |

拿到文本后用 `JsonClamp` 做一次**真正的 JSON 解析**（不是正则），把「比本机新」的版本字段压回本机版本，
其余字节原样保留。因此一次就能覆盖 Gson / fastjson / Moshi / kotlinx / 甚至模块不认识的解析器。

三条边界，都是刻意设计的：

- 只有**看起来是 JSON** 的文本才处理，图片、HTML、protobuf 原样返回；
- `charStream()`（Retrofit 各 Converter 的入口）只在 `Content-Type` 含 `json` 且声明长度不大于
  256 KiB 时才缓冲：**长度未知（chunked）同样处理** —— 要求长度已知曾让最常见的链路整层空转；
  读超预算时用 `PrefixedReader` 把原文原样接回去，绝不把一次下载读进内存；
- 解析失败（非法 JSON、非单个文档、超过 1 MiB）一律返回原文，**宁可不生效也不破坏响应**。

Cronet 的响应体走另一条路：它按块把字节交给应用的 `onReadCompleted(ByteBuffer)`，没有统一的
「整段文本」入口。模块在这一层做**逐块的最佳努力**——只有当这一块自己就是一个完整 JSON 文档、
是合法 UTF-8、并且改写后的字节仍能放进同一个 buffer 时才动手；JSON 被拆成多块、非 UTF-8、
或者改写后放不下，都原样放行，绝不截断响应。

### 6）跳转层：拦掉「直接跳商店」

不少强制更新根本不做版本比较：

```java
startActivity(new Intent(Intent.ACTION_VIEW,
        Uri.parse("market://details?id=" + getPackageName())));
```

这种跳转和前面几层完全无关。模块 hook `Activity` / `ContextWrapper` 的 `startActivity*`
（含带 `Bundle` 的重载，`startActivity(intent, options)` 不会走 `startActivity(intent)`），
当 Intent 的 data 恰好是**本应用自己**的商店详情页（`market://`、`samsungapps://`、`play.google.com`，
且 `id` 参数等于本包名）时直接丢弃，客户端不会看到商店页。

判定规则写在 `RewriteRules.isOwnStoreJump` 里，只针对自己的包名，因此指向别的应用、别的 scheme、
以及应用自己的 deep link 都不会被误伤。host 判定按**授权段边界**匹配，`https://play.google.com?id=…`
这种没有路径的写法同样会命中，而 `play.google.com.evil.example` 不会。

### 7）弹窗层：前面都失败时的兜底

前六层都在努力让应用**认为**自己是最新的。但有一类更新根本不做这个判断：服务端直接回一句
「当前版本已停止支持」，不带任何可以改写的版本号，应用弹个框就不让继续用。这时网络层无从下手，
能动的只有弹窗本身。

模块 hook 两种弹窗，因为能读到的信息不一样：

- **`AlertDialog`**（framework 与 `androidx.appcompat`）：标题、正文和三个按钮的文案直接读
  （`AlertController` 的 `mTitleView` / `mMessageView` 加 `getButton()`，都是反射拿的），判定交给
  `UpdateCopy.isForcedUpdate`——它**知道哪段文字是按钮**，所以最精确；
- **自绘 `Dialog`**：布局是应用自己的，只能在一个帧之后遍历视图树，收集最多 12 段 `TextView` 文案，
  交给 `UpdateCopy.isForcedUpdateFromTexts`。这里**区分不出按钮**，所以规则更严：**任意位置**出现
  「取消 / 稍后 / 跳过」就直接放过。

```java
// 只关「没有退路」的弹窗
文案里有 更新/升级/新版本 → 且
没有任何 取消/稍后/以后/跳过 → 且
有 立即/马上/前往/下载/安装 这类动作词
```

两个方向都刻意收窄：

- **有「稍后」「取消」按钮的弹窗一律不碰** —— 用户本来就能自己关掉，改它只会剥夺选择；
- **「退出」不算退路** —— 它杀掉应用，正是强制更新流程想要的结果，所以这种弹窗照样关掉；
- 「更新内容 / 更新日志 / what's new / 已是最新版本」这类文案是**否决词**，避免把更新日志误判成更新提示。

关闭动作会 `post` 到主线程再 `dismiss()`，不在 `show()` 的调用栈里直接关 —— 在 `show()` 内部关掉
弹窗可能留下半创建的窗口，反而让被保护的应用崩溃。

这一层不关心「应用为什么认为要更新」：服务端下发、H5 页面、缓存值，都能兜住。它也是唯一默认
**依赖文案**的一层，所以给了一个独立开关；误关掉正常弹窗时，关掉这个开关即可。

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

./gradlew :app:testDebugUnitTest
# 单元测试：VersionRules / Target
```

### 版本号

`versionCode` / `versionName` 不再写死。CI 从 git 推导后通过环境变量传入：

```bash
FREEZE_VERSION_CODE=$((1000 + $(git rev-list --count HEAD)))
FREEZE_VERSION_NAME=$(git describe --tags --always --dirty | sed 's/^v//')
```

本地构建可以用 `-Pfreeze.versionCode=1234 -Pfreeze.versionName=1.3.0` 覆盖，缺省是 `1000` / `1.2.0`。
兜底值刻意留在历史版本号之上，保证本地构建的包还能覆盖安装旧版。

### 签名

**必须配置固定签名**，否则每台机器 / 每次 CI 产出的 APK 签名都不同，用户无法覆盖升级
（`INSTALL_FAILED_UPDATE_INCOMPATIBLE`）。签名信息从环境变量或 `local.properties` 读取，
不要提交进仓库：

| 环境变量 | `local.properties` | 说明 |
| --- | --- | --- |
| `FREEZE_STORE_FILE` | `freeze.storeFile` | keystore 路径 |
| `FREEZE_STORE_PASSWORD` | `freeze.storePassword` | keystore 口令 |
| `FREEZE_KEY_ALIAS` | `freeze.keyAlias` | 密钥别名 |
| `FREEZE_KEY_PASSWORD` | `freeze.keyPassword` | 密钥口令（缺省同 keystore 口令） |

```bash
keytool -genkeypair -v -keystore freeze.jks -alias freeze \
  -keyalg RSA -keysize 4096 -validity 10000
```

也可以直接复制仓库里的 [`keystore.properties.example`](keystore.properties.example) 为 `local.properties` 再填写。
签名参数必须**全有或全无**：只配了一半会直接让构建失败，而不是悄悄退回 debug 签名。
`*.jks` / `*.keystore` / `local.properties` 已在 `.gitignore` 里。

CI 上把 keystore 以 base64 存进仓库 secret `FREEZE_KEYSTORE_BASE64`，再配好
`FREEZE_STORE_PASSWORD` / `FREEZE_KEY_ALIAS` / `FREEZE_KEY_PASSWORD` 三个 secret 即可；
未配置时会退回 debug 签名，并在构建日志里给出警告；只配置一部分则会直接失败。

### CI

仓库有两个工作流：

- [`.github/workflows/test.yml`](.github/workflows/test.yml)：PR 上跑单元测试 + `lintDebug`，上传测试与 lint 报告；
- [`.github/workflows/build.yml`](.github/workflows/build.yml)：推送到 `main` 或打 `v*` 标签时构建，
  产物以 `freeze-apk` 挂在 Actions 的 Artifacts 中；打标签时自动创建 Release。

两者都带 Gradle wrapper 校验、Gradle 依赖缓存和并发分组（同分支的新提交会取消旧任务）。
构建完成后工作流会自检 APK 内容（`META-INF/xposed/java_init.list`、`META-INF/xposed/module.prop`
以及 `classes.dex` 中的入口类），任何一项缺失都会让构建失败，避免发出装上去不生效的包。
构建失败时的日志只会从 `main` 分支推送到 `ci-log` 分支（PR 不再触发强推）。

## 项目结构

```
app/src/main/
├── java/com/uuapi/freeze/
│   ├── ModuleMain.java          # 模块入口，实现 XposedModule
│   ├── RequestVersionHook.java  # 请求头 / URL 参数里的版本号改写
│   ├── RequestBodyHook.java     # JSON 请求体里的版本号改写
│   ├── HttpUrlConnectionHook.java # HttpURLConnection 的 header 改写
│   ├── CronetHook.java          # Cronet 的请求头与响应体（运行时解析实现类）
│   ├── WebViewHook.java         # WebView.loadUrl 的 URL 参数 / 附加头
│   ├── PackageManagerHook.java  # 版本号伪装
│   ├── JsonVersionHook.java     # JSON 版本字段压制（库的 getter）
│   ├── JsonClamp.java           # 纯函数：解析并改写 JSON 文本（可单测）
│   ├── ResponseBodyHook.java    # 在解析前改写 OkHttp 响应体
│   ├── MarketJumpHook.java      # 强制跳商店的 Intent 拦截
│   ├── UpdateDialogHook.java    # 强制更新弹窗的关闭（第 7 层）
│   ├── UpdateCopy.java          # 纯函数：弹窗文案判定（可单测）
│   ├── LayerStatus.java         # 纯函数：各层状态与命中计数的编码（可单测）
│   ├── Diagnosis.java           # 纯函数：把层状态变成一句结论（可单测）
│   ├── RewriteRules.java        # 纯函数：是否改写 / 是否拦截（可单测）
│   ├── VersionRules.java        # 字段名匹配 + 版本号比较
│   ├── PackageRules.java        # 纯函数：按包名的额外版本字段规则（可单测）
│   ├── VersionProbe.java        # 装 hook 之前读取真实版本
│   ├── Target.java              # 被 hook 应用的状态（类加载器 / 真实版本 / 伪装版本）
│   ├── Reflect.java             # 反射工具（统一走目标包的 ClassLoader）
│   ├── AppContext.java          # 在目标进程里取 Context（反射，失败即降级）
│   ├── Logs.java                # 日志封装（INFO 同时回传到模块应用）
│   ├── StatusReporter.java      # 把状态事件异步回传给模块应用
│   ├── StatusLog.java           # 纯函数：状态记录的编码 / 截断（可单测）
│   ├── ModuleConfig.java        # 纯函数：开关的命名 / 解析 / 默认值（可单测）
│   ├── ConfigReader.java        # 目标进程侧：从模块应用读回开关
│   ├── FreezeProvider.java      # 模块应用侧的接收端（ContentProvider#call）
│   ├── Config.java              # 开关的当前值
│   └── MainActivity.java        # 说明页 + 开关 + 状态列表
└── resources/META-INF/xposed/
    ├── java_init.list           # 现代 API 的入口声明
    └── module.prop              # minApiVersion / targetApiVersion

app/src/main/res/
├── values/strings.xml           # 默认（英文）
├── values-zh-rCN/strings.xml    # 简体中文
├── drawable/                    # 自适应图标的前景 / 背景
└── mipmap-anydpi-v26/           # 自适应图标（minSdk 26，无需位图）

app/src/test/java/com/uuapi/freeze/
├── VersionRulesTest.java        # 字段名匹配 / 版本比较 / 按包名规则叠加的单测
├── PackageRulesTest.java        # 规则文本解析、包选择、键名归一化的单测
├── RewriteRulesTest.java        # 请求改写 / 商店跳转判定的单测
├── JsonClampTest.java           # JSON 文本改写（含格式保留 / 畸形输入）的单测
├── JsonRaiseTest.java           # 请求体方向的版本抬高单测
├── StatusLogTest.java           # 状态记录编码与截断的单测
├── ModuleConfigTest.java        # 开关解析与默认值的单测
├── ModuleMetadataTest.java      # module.prop / java_init.list 的一致性单测
├── UpdateCopyTest.java          # 强制更新弹窗判定的单测
├── LayerStatusTest.java         # 层状态编码 / 命中计数 / 通知时机的单测
├── DiagnosisTest.java           # 「网络层全盲」「只剩弹窗层」判定的单测
├── CronetHookTest.java          # Cronet 读块能否改写的单测（部分 JSON / 非 UTF-8 / 超长）
├── HttpRequestStreamTest.java   # HttpURLConnection 上传：小体改写 / 超大透传 / 非 UTF-8 原样
└── TargetTest.java              # 版本状态机的单测

keystore.properties.example      # 本地签名配置模板
```

> 目标类（`okhttp3.*`、`com.google.gson.*`、`com.alibaba.fastjson*`）一律通过
> `PackageReadyParam#getClassLoader()` 解析：模块自己的 ClassLoader 只看得见 boot classpath，
> 用它去 `Class.forName` 会静默失败，而且拿到的也不会是 App 实际使用的那个 `Class`。

## 参考项目

同类模块里有两个实现值得对照，本项目吸收了其中成本低、收益明确的部分：

| 参考项目 | 借鉴的做法 | 是否采纳 |
| --- | --- | --- |
| [PlayVersionSpoofer](https://github.com/byemaxx/PlayVersionSpoofer) | `PackageManager` 全签名覆盖：`PackageInfoFlags`、`getPackageInfoAsUser`、`getInstalledPackagesAsUser`、Android 13+ 的 `VersionedPackage` 重载 | 采纳（`PackageManagerHook` 按方法名前缀扫描，`VersionedPackage` 单独识别） |
| 同上 | 日志「首次命中打 INFO，后续只打 DEBUG」，debug 构建才输出详细日志 | 采纳（`Logs.debug` 受 `BuildConfig.DEBUG` 门控） |
| 同上 | CI 拆分（PR 跑测试 / 主干构建发布）、wrapper 校验、并发分组、签名密钥「全有或全无」 | 采纳（`test.yml` + `build.yml`） |
| 同上 | `keystore.properties.example`、自适应图标、默认英文 + `values-zh-rCN` | 采纳 |
| 同上 | DexKit 动态定位混淆方法 + 按已安装版本号缓存结果 | 未采纳：本模块拦截的都是稳定的公开 API，不需要扫 APK |
| [Hide My Applist](https://github.com/Dr-TSNG/Hide-My-Applist) | 作用域交给 LSPosed、模块自身只做说明页；配置走「模块应用写、目标进程读」的通道 | 采纳（`FreezeProvider` + `ConfigReader`） |
| 同上 | issue 模板、多语言 README、模板化的作用域配置 | 未采纳：模块没有需要模板化的配置 |

运行时开关用的是 **`ContentProvider#call`** 这条可验证的通道（模块应用侧实现 `FreezeProvider`，目标进程用
`ConfigReader` 每 15 秒拉一次），而不是 libxposed 的 `getRemotePreferences()`：后者的**写入侧**依赖框架与
模块应用之间的私有约定，无法在本地验证，写错了只会静默失效。

## 开关

打开模块应用即可看到「拦截层」七个开关，改动后**几秒内**对已运行的作用域应用生效，不需要强制停止或重装：

| 开关 | 关掉之后的后果 |
| --- | --- |
| 请求层 | 服务端收不到"已是最新"的版本号，靠服务端判断的更新检测恢复 |
| 请求体 | JSON 请求体里的版本号保持真实值（只影响 POST JSON 的应用） |
| 响应体层 | `Gson.fromJson` / `parseObject` 这类 POJO 绑定不再被压低（数据层仍然生效） |
| 数据层 | `org.json` / Gson / fastjson 的 getter 取值不再被压低 |
| 跳转层 | 强制跳商店的 Intent 不再被丢弃 |
| 弹窗层 | 强制更新弹窗不再被关掉；服务端直接下发的「请升级」框重新出现 |
| 伪装 versionName | 只伪装 `versionCode`，应用「关于」页显示真实版本名 |

开关存在模块应用的 `SharedPreferences` 里，目标进程通过 `ContentProvider#call` 每 15 秒拉一次。
读取失败时保留**编译期默认值**，所以模块绝不会因为读不到配置而变得更好或更坏。

### 按包名追加版本字段

内置的字段名匹配是**故意收窄**的：`versionCode`、`latest_version` 这类能认，`upgrade_code`、`pkgVer`
这类认不出来。与其把内置词表扩到容易误伤，不如让用户按包名补一条：

```
# 以 # 开头是注释
com.example.app = upgrade_code, pkgVer
com.other.app   = buildNo
```

规则文本写在模块应用的输入框里，随开关一起下发（每 15 秒），**移除规则也立即生效**。几条语义：

- 键名匹配前会归一化：`upgrade_code` / `upgradeCode` / `UPGRADE-CODE` / `upgrade.code` 是同一个规则；
- 显式规则**优先于所有启发式**，包括 `api_version` / `minVersion` 这类默认被排除的约束词——
  你自己点名的字段，模块不再替你判断；
- 规则只改变「哪些字段算版本」，**值规则不变**：请求方向仍然只在「恰好等于本机版本」时抬高，
  响应方向仍然只在「比本机新」时压低；
- 命中后启动日志里会有一行 `extra version keys: upgrade_code, pkgver`，方便确认规则读到了。

## 已知限制

- **关于页会显示假版本**：`versionName` 默认被报告成 `999.999.999`，App 自己的「关于 / 设置」页会照实显示它。
  关掉「伪装 versionName」开关就只伪装 `versionCode`（更新判断照样失效，
  因为 `versionCode` 已经是极大值）；代价是那些拿 `versionName` 跟服务端比的应用不再被拦截。
- **JSON 层只覆盖「Map 式」解析**：只有 `JSONObject.getXxx(key)` / `JsonObject.get(key)` 这类写法会被拦。
  `new Gson().fromJson(json, Bean.class)`、`JSON.parseObject(json, Bean.class)` 通过反射绑定字段，
  根本不经过这些 getter —— 这类写法由**响应体层**覆盖（见原理 5）。
- **请求层覆盖 OkHttp / HttpURLConnection / Cronet / WebView 入口**：OkHttp 的 header（含 `User-Agent`）、
  URL 参数、`RequestBody.create(MediaType, String)`、`FormBody$Builder.add`、
  `MultipartBody$Builder.addFormDataPart`；`HttpURLConnection` 的 header、请求体（≤64 KiB）与 JSON 响应体；
  Cronet 的 `addHeader`；WebView 的 `loadUrl` URL 参数与附加头。
  仍未覆盖：带文件的 multipart 部件、Cronet 的 URL 查询参数（URL 在 `newUrlRequestBuilder` 时已固定）、
  **WebView 页面内部自己发的 XHR / fetch**（H5 更新页最常见的形态，模块看不到）；
  OkHttp 被 relocate（改包名）的应用也拦不到。
- **`HttpURLConnection` 上传的两个边界**：超过 64 KiB 的请求体不再改写（原样透传）；缓冲期间 `flush()`
  不会提前发送数据，只有 `close()` 才发出，因此依赖「flush 即分段发送」的写法会看到数据晚一步。
- **PackageManager 覆盖边界**：已覆盖 `getPackageInfo*`（含 `AsUser`、`PackageInfoFlags`、`VersionedPackage`）
  与 `getInstalledPackages*`；`getPackageArchiveInfo`（本地 APK 文件）和 App 直接走
  `IPackageManager` binder 的调用不在覆盖范围内。
- **跳转拦截是静默的**：被拦掉的 Intent 直接当作「已启动」，调用方不会收到异常或结果。
  如果某个应用在跳转后等待 `startActivityForResult` 的回调，可能走不到后续逻辑；
  遇到这种情况关掉「跳转层」开关即可。
  只拦截 `market://` / `samsungapps://` / `play.google.com` 上**本包名**的详情页，
  指向别的应用或其它 scheme 的链接不受影响。
- **服务端判定**：如果更新判断完全在服务端完成且不参考客户端上报的版本（直接下发「请升级」文案或下载链接），
  前六层全部无效 —— 此时只有**弹窗层**还有机会，前提是这个提示以 `AlertDialog` 形式出现、且没有「稍后」这类退路。
- **弹窗层只认文案与 `Dialog` 家族**：`AlertDialog` / AppCompat 版本读得最准；自绘 `Dialog` 靠遍历视图树
  拿 `TextView` 文案，规则更严（任意位置出现「稍后」就放过），最多读 12 段、深度 20 层。Compose 弹窗、
  Flutter / React Native 自绘图元、以及非中英文文案都拦不到（该层静默放过，其余层不受影响）。
  被关掉的弹窗不会产生 `onDismiss` 回调，如果应用在那个回调里继续跳更新页，仍然会跳过去；
  遇到这种情况关掉「弹窗层」开关。
- **签名 / 校验和比对**：应用把自身签名、文件校验和与服务器比对时，本模块无效；如果应用对请求整体签名（含版本参数），
  请求层改写会导致验签失败，此时关掉「请求层」开关。
- **应用商店**：Google Play、各家应用商店自己显示的「更新」按钮来自商店进程，不受本模块影响。
- **功能开关**：少数应用会把 `versionCode` 当功能开关用（如 `if (versionCode >= 500)`），伪装后可能出现显示异常；取消勾选即可恢复。
- **OEM 定制**：模块 hook 的是 AOSP 的 `ApplicationPackageManager`，极少数深度定制 ROM 若替换了该类，版本伪装可能不生效（请求层与数据层仍然有效）。
- **响应体层覆盖 OkHttp 与 HttpURLConnection，Cronet 只是逐块尽力**：Cronet 把字节按块交给
  应用的 `onReadCompleted`，所以只有「这一块本身就是完整 JSON、是 UTF-8、改写后还放得进同一个
  buffer」时才会改；被拆成多块的 JSON 会整段漏掉。WebView 里的 H5 更新页、走原生库的请求完全不在
  覆盖范围内。OkHttp 一侧的 `charStream()` 还需要 `Content-Type` 含 `json`，长度未知（chunked）
  也处理，但超过 256 KiB 的响应会原样放行。
- **响应体层会改动业务数据**：如果应用对响应体做校验和 / 签名验证，改写会导致校验失败；
  关掉「响应体层」开关即可（其余层不受影响）。
- **状态回传依赖模块应用可达**：`FreezeProvider` 是 exported 的（作用域内的应用必须能访问），
  但它只接受「声称的包名 == 实际调用者包名」的记录，因此别的应用无法冒用别人的名字写日志；
  如果模块应用被停用，回传会静默失败，logcat 仍然正常。
- **开关有 15 秒延迟**：目标进程定时拉取配置，刚改完开关时可能还有一两个请求按旧值处理；
  强制停止并重开应用可立即生效。
- **JSON 层风险**：把 `version` 这类通用字段纳入匹配是为了覆盖更多应用，个别应用若用它表示配置版本，可能被压回本机版本号；关掉「数据层」开关即可。

## 调试

最直接的方式是打开 **Freeze** 应用本身：说明页下方的「状态」列表会按包名分组，每个包上方先给一行

```
5/8 层就绪 · 命中 12 次 · missing: body, dialog
```

—— 这一行就是诊断结论：**几层装上了、拦到了几次、哪几层没起来**。下面是该应用最近的拦截记录
（回传的是 INFO 级别的日志，与 logcat 同源）。列表最多保留每个应用 20 条、最多 32 个应用，可一键清空。

`missing` 里的名字就是下表的层标识（`request` / `body` / `pm` / `json` / `response` / `http` / `jump` / `dialog`）。
如果网络层（前五个）一个都没起来，这一行下面还会直接给出一句结论：该应用不走 OkHttp / HttpURLConnection，
能指望的只剩弹窗层——或者连弹窗层也没装上，那当前版本就拦不住它。

也可以直接看 logcat：

```bash
adb logcat -s Freeze
```

正常日志形如（每次进程启动一组，之后是拦截记录）：

```
I Freeze: preparing com.example.app
I Freeze: extra version keys: upgrade_code, pkgver
I Freeze: installed version is 1200 (1.2.0)
I Freeze: version spoof ready (9 PackageManager methods)
I Freeze: request version rewrite ready: okhttp3.Request$Builder (2 methods)
I Freeze: request version rewrite ready: okhttp3.HttpUrl$Builder (2 methods)
I Freeze: http url connection rewrite ready (2 methods)
I Freeze: cronet layer ready (resolved at runtime)
I Freeze: request body rewrite ready (3 entry points)
I Freeze: http request body clamp ready: com.android.okhttp.internal.huc.HttpURLConnectionImpl
I Freeze: webview url rewrite ready (2 methods)
I Freeze: org.json clamp ready (13 getters)
I Freeze: gson clamp ready (JsonObject.get)
I Freeze: response clamp ready (3 methods)
I Freeze: cronet response clamp ready: com.example.app.UpdateCallback
I Freeze: store jump blocking ready (5 methods)
I Freeze: update dialog dismissal ready (2 methods)
I Freeze: request version X-Client-Version: 1.2.0 -> 999.999.999
I Freeze: cronet request header X-App-Version: 1.2.0 -> 999.999.999
I Freeze: request body version raised
I Freeze: request body form field version: 1.2.0 -> 999.999.999
I Freeze: webview url version rewritten
I Freeze: http request body clamp: 4 chars of version fields raised
I Freeze: response clamp (string): 7 chars of version fields lowered
I Freeze: cronet response clamp: 6 bytes of version fields lowered
I Freeze: blocked forced update jump: market://details?id=com.example.app
I Freeze: dismissed forced update dialog: 版本过低
```

怎么判断哪一层真的生效了：

| 日志 | 含义 |
| --- | --- |
| `installed version unknown: the version-based layers ... cannot decide what counts as newer` | **最需要关注的一条**：读不到真实版本时，请求层 / 响应体层 / 数据层全部空转。现在会优先从 APK 文件本身读版本，正常情况下不该出现 |
| `extra version keys: ...` | 该应用读到了按包名追加的字段规则；后面列出的就是生效的键名 |
| `request rewrite skipped: okhttp3... not found` | 该 App 没打包 OkHttp（或改过包名），请求层、请求体层与响应体层对它无效 |
| `gson clamp skipped: gson is not part of this package` | 该 App 不用 Gson；org.json / fastjson 命中与否同理 |
| `request body version raised` | 请求体层生效：POST 的 JSON 里确实带了本机版本号 |
| `request body form field <name>: ... -> ...` | 表单字段（`FormBody` / multipart）里的版本号被抬高 |
| `http header <name>: ... -> ...` | `HttpURLConnection` 的 header 被改写；这条出现说明该应用不走 OkHttp |
| `http request body clamp ready: <类名>` | `HttpURLConnection` 的上传流已包装（最多缓冲 64 KiB） |
| `http request body clamp: N chars ...` | 上传的 JSON 体里有本机版本号，且被成功抬高 |
| `webview url rewrite ready (N methods)` | 应用里有 WebView，入口 URL / 附加头可以被改写 |
| `webview url version rewritten` | 某次 `loadUrl` 的 URL 里确实带了本机版本号，已改写 |
| `cronet layer ready (resolved at runtime)` | 该应用打包了 Cronet，且已从抽象 builder 解析出真实实现类 |
| `cronet request header <name>: ... -> ...` | Cronet 的请求头被改写 |
| `cronet response clamp ready: <类名>` | Cronet 的响应体层已挂到应用的 Callback 上 |
| `cronet response clamp: N bytes ...` | Cronet 的某一读块被改写；说明该响应是完整的小 JSON |
| `request body rewrite inactive: okhttp3 ...` | 该 App 不用 OkHttp，请求体层无效 |
| `response clamp (string/bytes/charStream): N chars ...` | 响应体层生效，N 是被压低的总字符数；`charStream` 说明命中了 Retrofit 的 Converter |
| `response clamp inactive: okhttp3 is not part of this package` | 该 App 不用 OkHttp，响应体层无效（JSON 层仍可能生效） |
| `blocked forced update jump: ...` | 拦到了一次强制跳商店；这条出现说明前几层没拦住、跳转层兜住了 |
| `store jump blocking unavailable` | 该 ROM 的 `Activity` / `ContextWrapper` 结构异常，跳转层未生效（其余层不受影响） |
| `update dialog dismissal ready` | 弹窗层已装上（`AlertDialog` 精确路径 + 任意 `Dialog` 的兜底路径） |
| `update dialog dismissal unavailable` | 该 ROM 连 `Dialog.show` 都取不到，弹窗层只能靠前六层 |
| `dismissed forced update dialog: ...` | 关掉了一个没有退路的强制更新弹窗，后面跟的是标题（或正文前 60 字） |
| 完全没有 `preparing ...` | 模块没被注入，检查 LSPosed 里的作用域勾选 |

各层都"跳过"是正常的——它只说明这个 App 走的是别的路径（例如更新判断完全在服务端）。

日志分两级：**每种参数名 / 字段名的首次命中打 INFO**（上表的 `request version ... -> ...` 就是首次命中），
之后同一参数只在 debug 构建里输出。这样高频接口既不会刷屏，也不会把每个请求的版本号写进日志。
Release 包默认没有逐次日志，需要逐次排查时请构建 debug 变体。

### 拦截了但应用仍然提示更新 / 仍然下载安装包

这是最常见的反馈。按下面顺序排查，绝大多数能定位到具体原因：

1. **先看状态页那一行**。`N/8 层就绪` 直接回答了三件事：模块有没有注入（0/8 就是没注入，检查 LSPosed
   作用域并强制停止重启）、哪几层没起来（`missing:` 后面）、以及有没有真的拦到东西（`命中 M 次`）。
2. **看有没有 `installed version unknown`**。有这一条说明版本没读到，**所有按值判断的层都是空转的**——
   模块会优先从 APK 文件读版本，如果仍然失败，请反馈 ROM 与 Android 版本。
3. **看这个应用走的是哪条通道**：
   - 有 `request version ...` / `response clamp ...` → 走 OkHttp，且层已命中。若仍提示更新，多半是应用把
     "有新版本"这个结论**缓存**下来了（SharedPreferences / 数据库 / 内存单例），下次启动直接用缓存值弹窗，
     不再发请求。这种情况网络层无法解决，见第 5 条；若弹窗没有「稍后」按钮，弹窗层会兜住。
   - 有 `http header ...` / `http response clamp` → 走 `HttpURLConnection`。
   - `missing:` 里有 `body` / `response` 而 `request` 是 ready → 该 App 不用 OkHttp，
     POST 的 JSON 体与响应体文本都改不到，只剩数据层与拦截层可用。
   - 有 `webview url version rewritten` → 入口 URL 里的版本已改写。若 H5 页面仍然提示更新，说明页面自己
     又发了一次 XHR 去问服务端（这条链路模块看不到），只能靠弹窗层或服务端判定。
   - 只 `preparing` + `version spoof ready`，其余全 skipped → 应用用的是 H5 页面的内部请求、
     原生库自己发请求，或打包了 Cronet 但没解析出实现类（日志里没有 `cronet layer ready`）；
     此时能指望的只有弹窗层（`dialog` 是否 ready 看状态页）。
4. **弹窗一闪而过 / 又弹出来**。说明命中了弹窗层但应用在 `onDismiss` 里继续走了更新流程，
   或者弹窗是自绘的 `Dialog`（`missing: dialog`）。前者关掉「弹窗层」对比验证，后者只能靠网络层。
5. **关掉「伪装 versionName」再试**。模块把 `PackageManager` 的 versionName 报告成 `999.999.999`，
   而响应体层把服务端的"最新版本名"压到**真实**版本名。如果应用拿这两个值做**相等比较**，
   就会得到一个不一致的结论从而弹窗。关掉这个开关后两边都以真实版本名为准，可以验证是不是这个原因。
6. **清缓存**。把应用的数据清掉（或至少强制停止后清缓存）再试——如果之前已经缓存了"有新版本"，
   不清掉的话模块再拦截也没用。

如果第 3、5 条都不成立，请把状态页截图（含那一行层状态）或 `adb logcat -s Freeze` 的输出发出来。

## 免责声明

本项目仅供学习 Android 逆向与 Xposed 框架使用。请勿用于绕过付费、破解或任何违反应用服务条款的场景，
由此产生的一切后果由使用者自行承担。

## License

[MIT](LICENSE)
