# TonCard Signer

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)

基于 **J3R180（JCOP4 P71D321）JavaCard** 的开源、纯离线 **TON 硬件冷签名方案**，包含两部分：

- **[`ton-applet/`](ton-applet/)**：运行在 J3R180 智能卡上的最小化 Ed25519 硬件钱包 Applet（AID `F0544F4E57414C01`），借用卡上原生 EC/RSA 硬件加速实现 Ed25519，私钥永不出卡。
- **[`ton-card-signer/`](ton-card-signer/)**：纯离线 Android NFC 签名器 App（**无 `INTERNET` 权限**），原生兼容官方 **Tonkeeper Signer 协议**，无需修改或重编译 Tonkeeper 即可完成硬件冷签名。

---

## 特性一览

- **私钥不出卡**：Ed25519 私钥保存在 J3R180 安全芯片中，由卡片完成 32 字节交易哈希的 Ed25519 签名（实测约 2.7 秒/次）。
- **原生对接原版 Tonkeeper**：
  - 通过 `tonkeeper://signer/link?pk=<hex>&name=<name>&local=true` 一键绑定本机 Tonkeeper，同时支持跨设备二维码绑定。
  - 自动承接 Tonkeeper 发出的 `tonsign://v1/`（同时兼容同机 `ACTION_SEND` 回传、`ACTION_VIEW` `return` 回调以及跨设备二维码发布）。
- **防盲签交易明文预览**：本地解析未签名 BOC（支持 **W5 / v5r1、W5 Beta、v4r1/v4r2、v3r1/v3r2**），清晰展示网络（`TON Mainnet` / `TON Testnet`）、金额（`GRAM`）、完整不可截断目标地址、备注、Jetton/NFT 详情，并对高危操作（全额转出 `sendMode=128`、销毁合约、添加扩展/插件、禁用签名授权或无法解析的盲签）标红警示。
- **标准助记词备份与恢复**：支持本地生成 24 词标准 TON 助记词或导入 12/24 词助记词写入卡片，双端公钥校验一致后立即清零手机内存中的 seed；亦支持卡内 TRNG 直接生成不可导出密钥。
- **纯离线与本地验签**：Android 端不申请任何网络权限；卡片签名返回后先由 BouncyCastle 本地二次验签通过，再交给 Tonkeeper 广播。
- **Material Design 3 界面**：深/浅双色自适应、3-Tab 导航（状态 / 密钥 / 安全）、底部 NFC 扫描进度弹层与实时跟手预测性返回动效。

---

## 仓库结构

```text
.
├── ton-applet/          # J3R180 JavaCard Applet（JavaCard 3.0.5 Classic）
│   ├── src/             # TonWalletApplet 与 JCEd25519/JCMathLib 裁剪实现
│   ├── third-party/     # 上游 MIT 许可与来源说明
│   └── README.md        # APDU 指令表、安装与限制说明
├── ton-card-signer/     # Android NFC 签名器 App（Material 3，Java 17）
│   ├── app/src/main/    # BOC/Cell/地址/助记词/交易解析、NFC 客户端、UI
│   ├── app/src/test/    # 与 ton4j 交叉校验的密码学与交易解析单元测试
│   └── README.md
└── LICENSE              # GNU General Public License v3.0
```

---

## 快速上手

### 1. 下载预编译产物（Releases）

从本仓库 [Releases](../../releases) 下载：
- `tonwallet.cap`：安装到 J3R180 智能卡（可用 [GlobalPlatformPro](https://github.com/martinpaljak/GlobalPlatformPro) 执行 `gp --install tonwallet.cap` 或手机端 GP 工具安装）。
- `TonCardSigner-vX.Y.Z.apk`：安装到带 NFC 的 Android 手机（Android 8.0+）。

### 2. 初始化卡片并绑定 Tonkeeper

1. 打开 **TonCard 签名器** → 切换到 **密钥** Tab → **生成 24 词助记词**（推荐）或导入已有 12/24 词助记词。
2. 妥善抄写备份 24 词，输入 4–8 位数字 PIN（新卡未设 PIN 时将自动设为此 PIN），点击 **卡片扫描** 贴卡写入。
3. 返回 **状态** Tab，点击 **绑定到 Tonkeeper**，Tonkeeper 会自动添加该硬件签名钱包（仅传入公钥）。
4. 在 Tonkeeper 中发起转账时会自动唤起本 App 预览交易详情，核对无误后输入 PIN 并贴卡约 2–3 秒即可完成签名并广播。

> 建议首次使用时先在 **TON Testnet** 或主网极小额跑通完整收发流程。

---

## 从源码构建

### 构建 Android App（`ton-card-signer`）

需要 JDK 17+、Android SDK（API 35）和 Gradle 9.x：

```bash
cd ton-card-signer
# 如未设置 ANDROID_HOME，请在 local.properties 中配置 sdk.dir
gradle assembleRelease
```

产物位于 `ton-card-signer/app/build/outputs/apk/release/app-release.apk`。

### 构建 JavaCard Applet（`ton-applet`）

1. 从 [`martinpaljak/oracle_javacard_sdks`](https://github.com/martinpaljak/oracle_javacard_sdks) 获取 `jc310b43_kit` 与 `jc305u3_kit`，放入 `ton-applet/libs-sdks/`。
2. 在 `ton-applet/` 目录运行：

```bash
gradle buildJavaCard
```

产物位于 `ton-applet/build/javacard/tonwallet.cap`。详细 APDU 协议请查看 [`ton-applet/README.md`](ton-applet/README.md)。

---

## 安全说明

- **无屏盲签边界**：智能卡本身没有屏幕，签名前的明文交易解析与核对在手机端完成；请始终核对本 App 展示的完整收款地址、金额与风险提示。
- **侧信道限制**：J3R180 无原生 Ed25519 硬件引擎，Applet 使用借用 EC/RSA 硬件原语的软件 Ed25519 实现，未针对物理功耗/时序侧信道攻击硬化；适合日常热/温钱包使用，大额资产建议分散或使用带屏专业冷钱包。
- **PIN 锁死机制**：连续输错 5 次 PIN 后卡片 `OwnerPIN` 会永久锁定，届时只能删除 Applet 重装；只要妥善保管 24 词纸质助记词，重装后可随时恢复同一钱包。
- **管理密钥**：装卡完成后建议修改 J3R180 的 GlobalPlatform ISD 默认管理密钥，防止他人贴卡删除 Applet。

---

## 致谢与许可

- 本项目整体采用 **GNU General Public License v3.0（GPL-3.0）** 开源，详见 [LICENSE](LICENSE)。
- `ton-applet` 中的 Ed25519 实现改编自 [Monoid](https://github.com/vilicvane/monoid-javacard)、[JCEd25519](https://github.com/LedgerHQ/JCEd25519) 与 [JCMathLib](https://github.com/OpenCryptoProject/JCMathLib)（均为 MIT License，原始许可保留于 [`ton-applet/third-party/`](ton-applet/third-party/)）。
- 遵循 [Tonkeeper Signer](https://github.com/tonkeeper/android) 公开深链协议。
