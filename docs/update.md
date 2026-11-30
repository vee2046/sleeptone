# 自动更新与版本号 — SleepTone

- 版本：v1.0
- 状态：已实现（v0.2.0 已走通全流程）
- 相关：[PRD](../prd.md) · [用户故事](./stories.md) · [测试场景](./test-scenarios.md)

面向普通用户的说明在 App 里的「关于与更新」区，这里只写技术细节。

---

## 1. 三件套版本号

| 名字 | 例子 | 在哪 | 干什么用 |
|---|---|---|---|
| App 版本 | `0.2.0` | `gradle.properties` → `appVersionName` | 用户看得见的发布版本，也是 GitHub Release 的 tag |
| 构建号 | `2` | `gradle.properties` → `appVersionCode` | 单调递增整数，Android 用它判断「是不是更新的版本」 |
| 算法版本 | `0.2.0` | `core/.../Core.kt` → `ALGORITHM_VERSION` | 算出来的结果是用哪套参数算的 |
| 参数指纹 | `4a967964c38e977` | 运行时按参数算出 | 参数改了就变，用来判断两晚数据能不能直接比 |

**唯一真源**是 `gradle.properties`：

```properties
appVersionName=0.2.0
appVersionCode=2
githubRepo=vee2046/sleeptone
```

**新旧比较只看构建号**，不看版本名字。用户可能拿到一个 `0.3.0` 但构建号更小的包
（从别的分支构建的），那不叫升级。

**App 版本和算法版本互不强制相等**：改界面文案不用动算法版本；
改了算法（哪怕只是加了个诊断字段）就应该 `ALGORITHM_VERSION` +1，
这样基线统计才会按算法版本分桶，不跟旧版本混算。

### core 是纯 Kotlin 库，不知道 App 版本

`core` 里没有 `BuildConfig`，也不该有。所以导出 JSON 里的 `app_version`
由 App 层在落库时补：

- `MonitorService.save()` 写入 `appVersion` 列（形如 `0.2.0 (2)`）
- `MonitorService.reportJsonWithAppVersion()` 在 JSON 顶层加 `app_version`

CLI 工具导出的 JSON **不含** `app_version`——CLI 没有 App 概念，
这是有意的不一致，不是 bug。

---

## 2. 分发：GitHub Release

不上架应用商店，只发 GitHub Release。

```
打 tag v0.2.0
   └→ .github/workflows/release.yml
        ├─ 校验 tag 的版本名 == gradle.properties 的 appVersionName（不一致直接失败）
        ├─ 跑单测
        ├─ 出 release 包（和本地包同一把签名密钥）
        ├─ 改名成 sleeptone-v0.2.0-2.apk
        ├─ 算 SHA-256
        ├─ 生成 sleeptone-release.json（版本号 + 附件名 + 哈希）
        └─ 建 Release，附上这两个文件
```

`sleeptone-release.json` 是权威版本信息：

```json
{
  "version_name": "0.2.0",
  "version_code": 2,
  "apk_asset": "sleeptone-v0.2.0-2.apk",
  "sha256": "c2971e5a..."
}
```

App 有它就用它，没有它就退回按附件名解析（`sleeptone-v<版本名>-<构建号>.apk`）。
**App 只认附件文件名**——tag 是人写的，可能写成 `v0.2.0` 也可能写成 `release-0.2.0`，
而文件名是脚本生成的，一定守规矩。

---

## 3. 检查更新

`UpdateChecker` 打两个 GitHub API：

1. `GET /repos/{owner}/{repo}/releases/latest`
2. `GET /repos/{owner}/{repo}/releases/latest/assets`（拿附件大小）

**不发任何用户数据**，请求里只有仓库地址。这是 App 唯一的网络请求
（用户可以在设置里关掉「启动时自动检查更新」）。

检查失败的处理：
- 手动点「检查更新」→ 显示失败原因
- 启动时自动检查 → **完全静默**，不打扰、不报错

隐私承诺收窄为：**录音和分析全程在本地，唯一网络请求是查版本号**。

---

## 4. 下载

下载到 `cacheDir/updates/`，不写外部存储。

- 先写 `xxx.apk.part`，下完再改名成 `xxx.apk`——**改名是原子的**，
  所以正式文件名一旦出现，就说明上次下载是完整收尾的
- 文件名固定 `sleeptone-v<版本名>-<构建号>.apk`
- **复用已下载的文件**：App 被系统杀掉重开、或者下载完没点安装就切走了，
  都不该再下一遍 10 MB。判据两条，任意一条成立就复用：
  1. 文件大小和 Release 声明的一致；
  2. 文件里能解析出签名证书（说明它是个结构完整的 APK，不是半截文件）。

第 2 条是安全网：大小对不上时，只有确认它是完整 APK 才复用。

---

## 5. 验签（这一步最容易出事）

更新包来自 GitHub Release。只要有人能往仓库里发一个 Release，
理论上就能让用户装上一个来路不明的 APK。

**规则：下载下来的 APK，签名必须和当前已装的这个 App 一模一样，
不一致就拒绝安装。**

### 为什么不用系统的 `getPackageArchiveInfo`

`getPackageArchiveInfo()` 是让**系统进程**去读 APK 文件的。
而更新包在 App 私有目录 `/data/user/0/<pkg>/cache/updates/`（mode 700），
系统进程读不到 → 返回 null → 拿不到候选包的签名 → 只能拒绝安装。

所以改成**自己读自己的文件**：新增 `ApkSignatures.kt`（纯 Kotlin，无 Android 依赖，
可以直接跑 JVM 单测）。

### 签名比较必须用字符串，不能用 ByteArray

`ByteArray.equals()` 比的是「同一个对象」，不是「内容一样」。
把 `ByteArray` 直接塞进 `Set` 再比较，**结果永远是不相等**。
所以统一转成证书的 SHA-256 小写十六进制字符串再比。

### 自己怎么读出证书

APK 的 v2/v3 签名放在「签名块」里，位置是：

```
[ 文件内容 ][ 签名块 ][ 中央目录 ][ EOCD ]
                        ^         ^
                        |         └── EOCD 里记着中央目录的偏移
                        └── 签名块紧挨在中央目录前面
```

签名块头部是 16 字节魔数 `APK Sig Block 42`，再往前 8 字节是整块大小。
块里是一串「id + 内容」，其中：

- `0x7109871a` = v2 签名
- `0x42726577` = v3 签名
- 其它 id（实测有 `0x504b4453` 依赖信息块、`0x42726577` 之外的填充块）**一律跳过**

**没有逐层拆 v2 块的嵌套结构**，而是：拿到 v2/v3 块的内容后，
在里面扫 `0x30 0x82` 开头的 DER 字节，用
`CertificateFactory.getInstance("X.509").generateCertificate()` 真校验一遍，
只认能解析成 X.509 证书的字节。

这样做的理由：公钥（SPKI）也是 DER，但不是证书，会被解析器拒掉——
天然排除，不会把公钥误当成证书。
v1 签名（老格式）另有兜底：从 `META-INF` 目录里找 `.RSA`/`.DSA`/`.EC` 文件，
用 `CertificateFactory.generateCertificates()` 读。

### 这算不算「自己校验签名」？

不算完全自己校验——我们只是**读出**证书做比对，没有自己验签。
真正的验签由系统安装器做，而且**系统一定会做**：
v2 签名覆盖了整个签名块和中央目录里的哈希，改一个字节系统就会拒绝安装。

所以 App 端这道校验的价值是：

1. **用户体验**：被篡改的包当场给出「这个安装包的签名和当前 App 不一致，已拒绝安装」，
   而不是让用户走到系统安装器才看到一个天书般的报错；
2. **纵深防御**：在把任何东西交给系统之前先拦一道。

我们这层的判断就算判错了，也**不会**导致装上未经系统验签的包。

---

## 6. 安装

验签通过后，用 `FileProvider` 把 APK 授权给系统安装器：

```
Intent(ACTION_VIEW)
    .setDataAndType(uri, "application/vnd.android.package-archive")
    .addFlags(FLAG_GRANT_READ_URI_PERMISSION)
```

Android 8+ 需要用户先允许「安装未知来源应用」，
没允许时 App 会跳到系统的 `ACTION_MANAGE_UNKNOWN_APP_SOURCES` 设置页。

安装是**覆盖安装**：升级后历史夜次记录一条不丢，数据库结构变化走迁移而不是重置。

---

## 7. 签名密钥是公开的

仓库里带着 `android-app/keystore/sleeptone.jks` 和 `keystore.properties`，
密钥口令都是 `sleeptone`。

**这是故意的**：这样本地编译出来的包和 Release 上的包签名一致，
互相能覆盖安装，用户从 Release 换到本地构建不会装不上。

代价是：**别人做的包和我们的包签名相同**。
所以仓库的写权限就是安全边界——能往仓库发 Release 的人，
能让所有用户装上他做的包。

这也是第 5 节那道验签**不能省**的原因：它保证装上的包一定和
「当前已装的那个 App」是同一个签名，攻击者想换包必须先拿到用户设备上的
那个 App 的签名材料——公开密钥做不到这一点。

| 风险 | 缓解 |
|---|---|
| 仓库写权限被盗 | 保护仓库协作者；开 GitHub 双重认证 |
| 公开密钥被滥用 | App 端强制验签 + 系统安装器强制验签 |
| 用户被诱导装第三方包 | 装之前 App 会拒绝并说明原因 |

---

## 8. 相关文件

| 文件 | 作用 |
|---|---|
| `android-app/src/main/java/org/sleeptone/android/update/UpdateModels.kt` | 版本模型 + Release 解析 + Markdown 转纯文本 |
| `.../UpdateChecker.kt` | 查 GitHub Release |
| `.../UpdateDownloader.kt` | 下载 + 复用已下载文件 |
| `.../ApkSignatures.kt` | 自己解析 APK 里的签名证书 |
| `.../UpdateInstaller.kt` | 验签 + 拉起系统安装器 |
| `.../UpdatePrefs.kt` | 仓库地址、自动检查开关、已忽略版本 |
| `.../UpdateViewModel.kt` | 更新状态机 |
| `android-app/src/main/java/org/sleeptone/android/ui/UpdateCard.kt` | 「关于与更新」界面 |
| `.github/workflows/release.yml` | 打 tag → 建 Release |
| `.github/workflows/ci.yml` | 单测 + 构建 |
