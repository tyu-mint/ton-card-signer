# TON Wallet Applet for J3R180

最小 TON 硬件钱包 applet，目标卡：J3R180（JCOP4 P71D321，JavaCard 3.0.5
Classic，无硬件 Ed25519）。手机端组装交易、算 unsigned body 的 hash，
卡只签 32 字节 hash，返回 64 字节 Ed25519 签名（与 Tonkeeper Keystone
路径同模式）。

## Ed25519 实现选型

- 采用 Monoid 项目（vilicvane/monoid-javacard，MIT）适配的
  JCEd25519 + JCMathLib（均 MIT，见 `third-party/`）。
- 原理：Edwards25519 转 Wei25519 曲线，点乘借卡上原生 EC XY-ECDH
  硬件加速；模运算借 RSA NOPAD 硬件。不是纯软件大数运算。
- Monoid 文档记录该实现已在 J3R180 上实测（doc/cards.md）。
- jc_curve25519 是 X25519 密钥协商原型，不做 EdDSA 签名，未采用。
- 本工程只抽取了 5 个核心类（CurveED25519 / CurveWEI25519 /
  ED25519Key / LibED25519 / LibMath），算法代码未改，仅改包名、
  去掉 Monoid 的 DerivedKey/ByteSource 依赖。CAP 组件约 7KB
  （.cap 文件 32KB 含 .class），卡上占用预估 8-10KB。
  当前卡只剩 4.6KB 空闲，安装前需删预装 SatoChip / JavaCard Memory
  腾空间，删完够不够需实测。
- 签名耗时：无实测数据。构成是 2 次原生 EC 点乘 + 数次 RSA 模乘 +
  SHA-512，预估 0.3-1.5 秒/次，装卡后实测为准。NFC 贴卡签名时
  手机端要容忍这个延迟（IsoDep timeout 设大）。

## AID

- 包 AID：`F0544F4E57414C00`（F0 私有 RID + "TONWAL" ASCII + 00）
- Applet AID：`F0544F4E57414C01`

## APDU 命令表

CLA 固定 `0x80`。先 SELECT applet AID。

| INS | 命令 | 数据 | 返回 | 前置条件 |
|---|---|---|---|---|
| 0x01 | GET_INFO | 无 | version(1) state(1) pinTriesLeft(1) | 无 |
| 0x02 | SET_PIN | PIN 4-8 字节 | 无 | 未设 PIN |
| 0x03 | VERIFY_PIN | PIN | 无；错返回 63Cx（x=剩余次数） | 已设 PIN |
| 0x04 | CHANGE_PIN | oldLen(1)+旧PIN+新PIN | 无 | 已验证 |
| 0x10 | GENERATE_KEY | 无 | 公钥 32B | 已验证 |
| 0x11 | IMPORT_KEY | seed 32B | 公钥 32B | 已验证 |
| 0x12 | GET_PUBLIC_KEY | 无 | 公钥 32B | 已有密钥 |
| 0x20 | SIGN | hash 32B | 签名 64B | 已验证 + 已有密钥 |
| 0x30 | RESET | 无 | 无（清密钥和 PIN） | 已验证 |

state：0=未设 PIN，1=已设 PIN 无密钥，2=就绪。
PIN 错 5 次 OwnerPIN 永久锁定，只能删 applet 重装（密钥随之丢失，
务必先备份 seed 或确保钱包里没钱）。deselect 自动清验证状态。

注意 SIGN 签的是传入的 32 字节本身作为 Ed25519 消息（pure Ed25519，
非 Ed25519ph）。TON 钱包签名正是 sign(unsignedBody.hash())，对齐。

## 构建

VM 本地：`./build-local.sh buildJavaCard`
（Java HTTPS 代理坏，tools/maven_proxy.py 经 curl 转发 Maven；
工具链 gradle-javacard 1.8.0 + JC310b43 kit 编译、target JC305u3，
SDK 在 libs-sdks/，源自 martinpaljak/oracle_javacard_sdks。）
产物：`build/javacard/tonwallet.cap`，已通过 JavaCard verifier。

## 安装（实卡，未执行）

```
gp --install tonwallet.cap
```

默认密钥卡直接装；若卡已改密钥加 `-key` 参数。装前先删
SatoChip / JavaCard Memory 腾空间（GP Pocket 或 gp --delete）。

## 测试步骤（装卡后）

1. SELECT `F0544F4E57414C01`，GET_INFO 应返回 `01 00 05`。
2. SET_PIN（如 123456），VERIFY_PIN，GENERATE_KEY 记下公钥。
3. SIGN 一个已知 hash，用手机/电脑 Ed25519 库验签
   （消息 = 那 32 字节，公钥 = 第 2 步返回）。
4. IMPORT_KEY 导入已知 seed（如全 0x01×32），核对公钥与
   标准 Ed25519 库推导一致，SIGN 后验签。
5. 错 PIN 计数、deselect 后 SIGN 应返回 6982、RESET 后
   GET_INFO 回到 state 0。
6. 计时：连续 SIGN 10 次测平均耗时。

## 已知限制

- 盲签：卡没屏幕，签什么 hash 全凭手机端。手机被黑可骗签，
  与 Satochip 同级风险。确认页 UI 是唯一防线。
- 软件 Ed25519 非恒定时间（上游明示未做侧信道/故障攻击硬化）。
  物理接触 + 专业设备可测时序/功耗。日常威胁模型可接受，
  大额别放。
- seed 明文存 EEPROM（靠芯片防读），无加密封装、无助记词派生
  （IMPORT_KEY 直接吃 32B seed；BIP39/SLIP-0010 派生在手机端做，
  或 GENERATE 后无备份导出——生成即不可导出，丢卡丢币，
  重要钱包建议手机端生成 seed 导入并纸质备份）。
- 单密钥单钱包，无多账户派生。
- 未在实卡/模拟器验证：jCardSim 需 Monoid 的模拟器补丁才能跑
  这套 EC/RSA 技巧，本次未搭。首次装卡按上面步骤验，
  尤其公钥推导和验签两步，过了再往钱包转钱。
- RAM：签名路径用若干 transient 数组 + 原生 EC/RSA 对象，
  Monoid 在同卡跑通全功能，本 applet 更小，风险低但未实测。
