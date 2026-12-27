# TonCard 签名器（Android 客户端）

用于 **J3R180（JCOP4 P71D321）** + `TonWalletApplet`（AID `F0544F4E57414C01`）的纯离线 Android NFC 硬件签名器，**原生兼容官方 Tonkeeper Signer 协议**，无需修改或重新编译 Tonkeeper。

## 核心能力

1. **绑定 Tonkeeper（Link）**：免 PIN 读取 J3R180 公钥，通过 `tonkeeper://signer/link?pk=<hex>&name=<name>&local=true` 一键添加为本机硬件签名钱包；同时提供本机/跨设备模式切换的绑定二维码。
2. **防盲签明文预览与签名（Sign）**：
   - 承接 `tonsign://v1/`（兼容 `ACTION_SEND` `startActivityForResult`、`ACTION_VIEW` `return` 回调及 `tonkeeper://publish?sign=...` 二维码回退）。
   - 本地解析未签名 BOC（支持 W5/v5r1、W5 Beta、v4r1/v4r2、v3r1/v3r2），完整展示网络、金额（`GRAM`）、不可截断的目标地址、备注、Jetton/NFT 详情与高危警告（如 `sendMode=128` 全额转出、销毁合约、扩展/插件权限修改）。
   - 贴卡前严格比对卡片公钥与请求 `pk`（不一致立即中止，不消耗 PIN 次数）；卡内签名后经 BouncyCastle 本地验签通过再回传。
3. **密钥管理**：支持生成 24 词标准 TON 助记词、导入 12/24 词助记词写入卡片（写卡双端比对公钥后立即清零内存 seed），以及卡内 TRNG 直接生成。
4. **安全与交互**：无 `INTERNET` 权限；支持修改 PIN（4–8 位）、重置卡片（RESET）、脱敏 APDU 日志；Material Design 3 深/浅双色主题、全屏安全区（WindowInsets）、底部 NFC 扫描弹层与实时跟手预测性返回动效。

## 本地构建与测试

```bash
# 确保已安装 JDK 17+ 与 Android SDK (compileSdk 35)
# 在当前目录创建 local.properties 指向 Android SDK，或设置 ANDROID_HOME
gradle assembleRelease
```

单元测试位于 `app/src/test/java/io/github/tyumint/toncardsigner/TonCryptoAndTxTest.java`，与 `ton4j` 逐字节交叉校验 BOC/Cell 哈希、TON 助记词 seed/公钥派生、Ed25519 验签、TON 地址编码及 W5/V4R2 交易解析。
