# Samsung SemStub (LSPosed)

> 在**非三星 ROM**（小米/红米、一加、AOSP……）上给三星 App 补上 `android.os.SemSystemProperties`，让它们不再一启动就崩。

作者：**小满 & miskey0319**

---

## 1. 为什么需要它

非三星手机装三星官方 App（Galaxy Wearable / Samsung Account / Samsung Health）后，点登录或启动时常见：

```
Process: com.osp.app.signin
java.lang.RuntimeException: Unable to get provider
  com.samsung.android.samsungaccount.utils.accounts.AccountManagerProvider:
  java.lang.NoClassDefFoundError: Failed resolution of: Landroid/os/SemSystemProperties;
```

`android.os.SemSystemProperties` 是**三星 ROM 的 framework 类**，AOSP 系 ROM 的 `android.jar` 里没有。App 初始化 ContentProvider 时解析到它就 `NoClassDefFoundError`，进程崩溃——用户侧表现就是「点了没反应 / 一闪而过」。

KnoxPatch 这条路走不通：它自身依赖三星的 `com.samsung.device` 共享库，非三星机器上安装直接：

```
INSTALL_FAILED_MISSING_SHARED_LIBRARY:
Package io.mesalabs.knoxpatch requires unavailable shared library com.samsung.device
```

## 2. 原理

LSPosed 模块，把一份只含 `android.os.SemSystemProperties` 的迷你 dex 注入目标 App 自己的 ClassLoader，**三级兜底**：

| 顺序 | 时机 | 手段 |
|---|---|---|
| 1 | `handleLoadPackage` 回调 | `ActivityThread.currentApplication()` 取 Context，把 stub dex 写进 `codeCacheDir`（设只读），用 `DexClassLoader` 取出 `dexElements` 合并进 App 的 `DexPathList.dexElements` |
| 2 | 回调时 Application 尚未 attach | hook `Application.attach`，attach 完再注入 |
| 3 | 以上都失败 | hook `ClassLoader.loadClass`，遇到该名字直接返回模块内的同名类 |

优先走第 1 条：App 自己的 classloader **真正拥有**这个类，可避开 ART 的 class loader 一致性检查（跨 loader 返回类有时会报 `Class loader returned wrong class`）。

`SemSystemProperties` 所有 getter 返回**调用方传入的默认值**，不伪造任何三星属性，语义等价于「属性不存在」。

## 3. 内置作用域

```
com.osp.app.signin                          Samsung Account
com.samsung.android.app.watchmanager        Galaxy Wearable
com.samsung.wearable.watchuniteplugin       Watch Manager 插件
com.sec.android.app.shealth                 Samsung Health
com.samsung.android.shealthmonitor          Samsung Health Monitor
```

## 4. 安装

1. 需要 **root**（Magisk / KernelSU）+ **LSPosed（Zygisk 版）**
2. 安装 `SemStub-v1.3.apk`（见 Releases）
3. LSPosed Manager 启用模块，作用域勾上上面 5 个包
4. **重启手机**（Zygisk 只在 zygote 启动时读模块列表）
5. 验证：

```bash
adb logcat -s SemStub
# 期望：
# SemStub: injected into com.osp.app.signin -> class android.os.SemSystemProperties loadedBy=dalvik.system.PathClassLoader
# 或（兜底路径）
# SemStub: served android.os.SemSystemProperties to com.osp.app.signin
```

## 5. 构建

手机上（Termux）就能编，不需要 Android Studio：

```bash
# 依赖：JDK 17、aapt2、android.jar、r8.jar、uber-apk-signer.jar
bash build.sh
```

`build.sh` 流程：
1. 单独编译 `android.os.SemSystemProperties` → `stub.dex`
2. `base64` 内嵌成 `StubDex.java`（运行时不需要读模块 APK 路径）
3. 编译模块 + xposed 桩 → `classes.dex`
4. `aapt2 link` 生成二进制 Manifest → 拼包 → `uber-apk-signer` 签名

> `stub/` 里是自写的 xposed API 桩，**只用于 javac 通过编译，不会打进 dex**。构建用 `-implicit:none` 隔离，并用 dex 解析器验证过产物只定义 5 个类、没有 `de/robv/*`。

## 6. 版本历史

| 版本 | 变更 |
|---|---|
| v1.0 | 初版：hook `ClassLoader.loadClass` 返回模块内的类 |
| v1.1 | 修**无限递归**（`stub()` 里的 `Class.forName` 会命中自己的 hook → StackOverflowError）；加 `ThreadLocal` 重入保护；失败后不再重试 |
| v1.2 | 主路径改为**注入 dexElements**（避开 ART 跨 loader 检查）；动态 dex 写完后 `setReadOnly()`，绕开 Android 14+ 的 `Writable dex file is not allowed` |
| v1.3 | 修**注入时机**：LSPosed 回调时 `Application.attach` 可能已经执行完，原方案会静默失效；改为回调里先用 `ActivityThread.currentApplication()` 立即注入，attach hook 降为第二级 |

## 7. 已知限制

- 只补 `android.os.SemSystemProperties` 一个类。目标 App 若还缺别的三星 framework 类会继续崩——`logcat` 里的 `Failed resolution of: Lxxx;` 会直接告诉缺哪个，照着扩即可。
- 不伪造三星设备身份（不碰 `ro.product.*` / Knox 状态），只是让「类不存在」不再导致崩溃。
- 不保证三星 App 全部功能可用（依赖 Knox / 三星钱包 / 生物识别的部分仍然不行）。

## 8. License

GPL-3.0
