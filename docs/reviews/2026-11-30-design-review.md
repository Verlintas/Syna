# Syna 设计评审报告

- **评审对象**: `/Users/apple/orca/projects/Syna`(提交 `8d71bce`)
- **评审范围**: 协议与密码学设计、客户端架构、服务端架构、与前沿实现的方向对照
- **评审方式**: 只读代码 + 文档 + 公开资料对照。评审过程未修改仓库中任何文件;本报告是唯一新增文件。
- **基准文档**: `docs/protocol.md`、`docs/m1-status.md`、`docs/reviews/2026-11-30-audit/`
- **定位**: 方向级问题。细节缺陷不在此重复,请见 `2026-11-30-audit/consolidated.md`。

---

## 0. 一句话结论

> Syna 不是一个"有 bug 的成品",而是一个**协议层设计得比实现层干净得多**的项目。真正的问题不在细节,而在三条结构性断层:**协议假设了一个事务型的"加密 → 发件箱 → 落盘 → 发送"管道,而客户端根本没有发件箱**;**群组选了一条线性扇出的死路**;**身份模型把"一人一钥一辈子"写死进了 ID 的哈希里,没有留任何迁移空间**。

前两条会在真实网络条件下直接导致**密码学级别的失效**(AES-GCM nonce 复用),第三条会在产品第一次遇到"我要换手机"时变成推倒重来。

---

## 1. 总体判断

| 维度 | 评分 | 说明 |
|---|---|---|
| 协议规范质量 | **A−** | `protocol.md` 写得相当扎实:域分隔、AAD 绑定 header、skip key 上限、canonical CBOR、明确的"什么不防"章节。这是全项目最强的资产。 |
| 协议实现忠实度 | **C** | 规范里的关键保护(填充、跨 ratchet 乱序、认证前不变更状态)**在代码里不存在或顺序颠倒**。 |
| 客户端架构 | **D** | 无发件箱、无事务、全局单锁、全量状态重写、同步 fsync。 |
| 服务端 | **C+** | 功能完整、代码干净,但单连接 Mutex、无 TTL/配额/限流、明文 token,定位是"玩具级 relay"。 |
| 演进空间 | **D−** | 无多设备、无密钥轮换、无后量子路径、无密钥透明、群组无前向保密。**这三项都不是加功能能补的,是改协议才能补的。** |

---

## 2. 协议与密码学:方向性问题

### 2.1 【P0,最严重】协议假设了事务型发送管道,实现没有 —— 直接导致 nonce 复用

这是整个评审中唯一一个会被称为"灾难性"的发现,且它**不是既有审计里那条 "ratchet before auth"**,而是一个独立的新问题。

**nonce 是确定性的**:

```rust
// core/src/session.rs:707-710
let nonce_full = hmac_sha256(chain, &[0x03])?;
let mut nonce = [0_u8; NONCE_LEN];
nonce.copy_from_slice(&nonce_full[..NONCE_LEN]);
Ok((message_key, next_chain, nonce))
```

`(message_key, nonce)` 完全由 `(chain_key, 链内序号)` 决定。这本身没错——这是 Double Ratchet 的标准做法(Signal 也是如此),**前提是链状态与密文必须原子地一起提交**。

**客户端的实际顺序**:

```kotlin
// SynaRepository.kt:1797-1819
session = establishSessionLocked(...)
val envelope = session.encrypt(bodyBytes, ...)      // ① 消耗链步进,推进 send_n
client.sendEnvelope(...)                            // ② 网络 POST(可能几十秒)
current = current.copy(... status = SENT ...)
persistLocked()                                     // ③ 才落盘(全量 blob + fsync)
```

群组扇出更糟——**每一轮循环都发送,但只在循环结束后落一次盘**:

```kotlin
// SynaRepository.kt:1290-1337
for (member in group.members) {
    val envelope = session.encryptGroup(...)   // 推进链
    client.sendEnvelope(...)                   // 立即发出
}
persistLocked()                                // 所有成员发完才落盘
```

**失效场景**(都很常见,不是极端情况):

1. 用户在弱网下点发送,App 卡在 ②;
2. Android 因内存压力 kill 掉进程(前台服务也不保证);
3. 重启后从磁盘加载的是**①之前**的会话状态;
4. 用户重试 / 应用自动重发 → 同一个 `(message_key, nonce)` **配上一段不同的明文**。

后果:两条密文异或即得两段明文异或;更严重的是**同密钥下 GHASH 认证密钥 H 可被恢复**,攻击者可对该消息密钥下任意伪造密文。这一条直接击穿了协议宣称的 AEAD 保证。

**为什么这是"方向性"而非"细节"**:`protocol.md` §5/§6 的整个设计——确定性的派生 nonce、`MAX_SKIP` 的跳过密钥缓存、`to_state_bytes()` 序列化整个 ratchet——**都建立在"状态提交先于密文暴露"这个隐含前提上**。协议的密码学是对的,但它把一个**存储事务语义**的约束留给了调用方,而没有在核心库里用 API 形状强制它。任何调用方都会踩。

**正确的形状**应该是核心库里提供一个原子原语:

```
prepare(payload) -> PendingCiphertext   // 推进内存态,返回待发送密文 + 新状态
commit(pending)                          // 调用方持久化新状态后才允许
abort(pending)                           // 显式回滚(仅在没有发出时合法)
```

发送路径必须是 `prepare → persist(new state) → send →(on failure)保留密文用于重试`,**而不是 `encrypt → send → persist`**。重试时必须**重发同一份密文**,绝不能重新加密。

---

### 2.2 【P0】`Session::decrypt` 在认证通过前就变更状态

```rust
// core/src/session.rs:268-280  —— DH ratchet 已经应用
self.root_key = root;
self.recv_chain = Some(chain);
self.recv_ratchet_pub = Some(ratchet.dh_public);
self.recv_n = 0;
self.send_chain = None;

// core/src/session.rs:296-311  —— 跳过密钥已写入、recv_n 已推进
self.skipped.insert(...);
self.recv_chain = Some(next_chain);
self.recv_n += 1;

// core/src/session.rs:316      —— 最后才验证
key.open(&nonce, &aad, &envelope.ciphertext)
```

`docs/protocol.md` 明确写了 AEAD 失败**不得**变更会话状态。代码是反的。

**攻击后果**:一个恶意/被攻破的服务器(而 Syna 的威胁模型恰恰假设服务器不可信)只需投递一条携带**任意 `dh_public`** 的伪造信封,客户端就会:

- 用 `kdf_root` 推进 root_key(**不可逆**);
- 把 `recv_ratchet_pub` 设成攻击者的值;
- 清空 `send_chain`。

此后真实对端的所有消息都解不开,且**发送方也废了**(`send_chain = None` 会触发一次新的 DH,但 root_key 已经跑偏)。这是一条**永久性、单包即可触发的 DoS**,且受害者无法自愈,只能重新握手。

客户端还把它持久化了:

```kotlin
// SynaRepository.kt:2794-2797
val plaintext = session.decrypt(envelope)   // 抛异常
...
current = current.copy(sessions = upsertSessionLocked(...))
persistLocked()
```

虽然异常跳过了 persist,但 `sessions` map 持有的是**同一个被就地修改的对象引用**,任何后续的 `persistLocked()`(比如收下一条正常消息)都会把这个被污染的状态写进磁盘。

**修法**:`decrypt` 必须在副本上运算,`open()` 成功后才一次性提交;或者干脆用 `&self` 返回 `(plaintext, new_state)`。

---

### 2.3 【P1】跨 ratchet 的乱序消息会被静默丢弃

规范要求两件事,代码里**两件都没有**:

1. **保存旧发送链的跳过密钥到 `rh.pn`**。代码只处理 `ratchet.message_number < self.recv_n`(同一链内乱序,`session.rs:282-285`),**完全没有 `previous_chain_length` 的使用**。所以一条在 DH 步进**之前**发出、但因网络乱序在步进**之后**到达的消息,直接 `ReplayWindow` 丢弃。

2. **`used_ratchet_pubs` 重放防御**。代码靠 `self.recv_ratchet_pub != Some(ratchet.dh_public)` 判断是否要步进(`session.rs:268`),但**没有任何已用 dh_public 的记录**。攻击者可以先投递一条**未来**的 ratchet 公钥(见 2.2),等真实消息到达时对其做二次步进。

`docs/protocol.md` §5 把这两条写成 MUST。这是一个**明确的规范-实现缺口**,不是解释空间。

---

### 2.4 【P1】填充完全没有实现 —— 元数据面是敞开的

规范 §6 定义了 12 级桶(512 B … 1 MiB):

> Choose the smallest bucket `B` in `{512, 1024, ..., 1048576}` such that `B >= 16 + 4 + len(payload)`. Set `pad_len = B - 16 - 4 - len(payload)` and `padded = payload || 0x00*pad_len || u32be(pad_len)`

**代码里一个字都没有**。`core/src/` 全仓检索 `pad_len|BUCKET|bucket|unpad` **零命中**;Android 侧所有 `padding` 命中都是 Compose 的 `Modifier.padding`。

`docs/m1-status.md:145` 把 Padding 列为已知缺口——所以**这不是疏漏,是主动推迟**。但它的方向性意义被低估了:

- 没有填充,**每条消息的密文长度就是明文的长度**。服务器(以及任何观察者)可以精确区分"嗯"、"好的"、一个 URL、一段代码、一张图。对一个以"服务器不可信"为核心威胁模型的系统来说,这是**最大的元数据泄漏面**,而且它是最容易补的一项。
- 更微妙的是,编码层已经实现了**标识符**的定长/去填充(`core/src/encoding.rs`),说明作者知道填充的价值——只是把它当成了 M2 的事。
- 一旦线上有真实用户,**加填充就是协议破坏性变更**(密文长度变化),要么全网升级,要么永远不加。**这类决定越晚越贵。**

---

### 2.5 【P1】CBOR 解码比编码宽松得多,打破"canonical"的隐含假设

```rust
// core/src/cbor.rs:41-48
pub fn decode(bytes: &[u8]) -> Result<Value, CborError> {
    let value: Value = ciborium::de::from_reader(&mut cursor)?;
    if cursor.position() as usize != bytes.len() { return Err(CborError::Decode); }
    Ok(value)
}
```

`decode` 只检查"没有尾随字节"。它**不做**:

- canonical key 顺序检查(`map()` 编码时会排序,但解码时不验证);
- 重复键拒绝(`ciborium::Value::Map` 是 `Vec<(Value, Value)>`,重复键原样保留;取字段时取第一个还是最后一个,取决于 `require_*` 的实现);
- 非最短长度编码拒绝。

**影响**:`identity.rs` 里签名验证是对**重新编码**后的 canonical 字节做的,而 transcript hash 用的是**收到的原始字节**——两套字节观并存。只要有一个实现细节依赖"原始字节 == canonical 字节",就会出现**签名验证通过但 transcript 不同**的分裂,也就是**签名歧义**。

**修法**:`decode` 应该直接拒绝非 canonical 输入(RFC 8949 §4.2.1 的 deterministic encoding),这样"原始字节 == canonical 字节"才成为可依赖的不变量。这不是性能问题,是**协议不变量**问题。

---

### 2.6 【P1】群组:pairwise 扇出是一条有上限的死路

当前设计(`core/src/group.rs` + `SynaRepository.kt:1258-1343`):

- 每个群消息对**每个成员**单独加密一次(pairwise 会话复用);
- 在**全局 Mutex 内**串行发 N 次 HTTP;
- 一个成员失败 → 整条消息标 FAILED,其他成员已经收到了;重试会**重复投递**给已成功的成员;
- `MAX_GROUP_MEMBERS = 256`(`group.rs:30`),但 `protocol.md` 写的是 100 —— **代码和规范已经不一致**;
- 接收端**不校验发送者是否在成员列表里**:

```kotlin
// SynaRepository.kt:3121-3131
if (group.membershipHashHex != info.membershipHashHex) { ...同步... }
val session = sessions[info.senderIdHex] ?: throw ...
val plaintext = session.decrypt(envelope)
```

它只校验了 `membership_hash` 一致,**没有校验 `info.senderIdHex ∈ group.members`**。一个已退群但保留着旧会话的成员,仍然可以对群成员发消息,客户端会照常显示在群里。

**方向性问题**:

1. **无群组前向保密**。pairwise 扇出意味着群消息的安全性完全依赖 N 个 pairwise 会话;成员被移除后,**他掌握的旧密钥永久有效**,而剩余成员之间没有任何"重密钥"动作(epoch 只用于路由,不用于密钥)。
2. **无后妥协安全**。一次群消息泄露(比如某成员设备丢失)会暴露该成员视角的**全部历史**,且没有任何机制能"愈合"。
3. **O(n) 串行网络**。256 人群的一条消息是 256 次串行 HTTPS 请求,且全程持锁。这在移动网络上是**几十秒到几分钟**的 UI 冻结。

**前沿对照**:这正是 MLS(RFC 9420)存在的理由。TreeKEM 把每次成员变更的密钥更新从 O(n) 降到 O(log n),并且**天然提供**群组前向保密 + 后妥协安全 + 成员移除即重密钥。RFC 9750(MLS 架构)2025 年已发布,PQ 混合密码套件(`draft-ietf-mls-pq-ciphersuites`,ML-KEM + X25519)在 2026 年 11 月已进入 IESG last call。

**但要说句公道话**:2025 年的实证研究(arXiv 2502.18303)测量了 MLS 的实际部署开销,发现在**中等规模(<100 人)**下,TreeKEM 的 commit 开销与线性扇出差距并没有理论上那么大,工程复杂度却是数量级的差别。所以对一个 M1 项目,"先用 pairwise 扇出、把接口抽象成 `encrypt_for_group()` 以便未来替换"是**合理的路径**。问题在于——**当前代码没有这层抽象**:`encryptGroup` 直接把 `group_id/epoch/membership_hash` 塞进 pairwise header(`session.rs:225-227`),群语义和 1:1 语义在密码学层纠缠在一起,未来换 MLS 需要重写整个 envelope 层。

---

### 2.7 【P1】无后量子迁移路径,且协议层没有留钩子

现状:`X25519` + `Ed25519` + `HKDF-SHA256` + `AES-256-GCM`(`core/src/crypto.rs`),单一套件 `SUITE_CLASSIC`(`session.rs:218`)。

协议里**有**版本和套件字段——这是好的。但:

- 没有"混合密钥协商"的概念。后量子迁移的标准做法是**混合**:`X25519 + ML-KEM-768` 的共享密钥拼接后进 KDF。若协议在设计时没有把"共享密钥是一个**字节串**而不是一个 DH 输出"抽象出来,加 PQ 就是改 KDF 签名、改 handshake、改 prekey bundle、改所有测试向量。
- **没有 PQ ratchet**。即使初始握手换成混合,长期会话的**棘轮本身**仍只是 DH——攻击者只要记录密文,未来量子计算机就能解出 ratchet 的每一步。Signal 在 2025 年发布的 **SPQR / Triple Ratchet** 正是解决这个问题:在 Double Ratchet 之上叠一层稀疏的 PQ ratchet,用 ML-KEM 封装定期"注入"新的量子安全密钥材料,代价是可控的带宽。

**方向性判断**:Syna 现在做 PQ 是过早的,但**现在不预留抽象是错的**。最小改动:把 `kdf_root` 的输入从 `&[u8; 32]`(DH 输出)改成 `&[u8]`(共享密钥字节串),并让 `SUITE_*` 常量真正参与派生域分隔。这是**几行代码**,但决定了未来是"加一个套件"还是"重写会话层"。

---

### 2.8 【P1】身份模型是一条结构性死路

```rust
// core/src/encoding.rs:47-51
pub fn from_public_key(public_key: &[u8; 32]) -> Self {
    let digest = sha256(public_key);
    raw.copy_from_slice(&digest[..SYNA_ID_BYTES]);   // 16 字节 = 128 bit
}
```

**Syna ID = SHA-256(Ed25519 签名公钥)[0..16]**。这意味着:

1. **ID 与一把密钥永久绑定**。换密钥 = 换 ID = 换联系人 = 所有会话、群成员关系、历史全部失效。
2. **`device_id` 永远是 0**(`identity.rs:50-51`, `130`)。多设备在协议层**不存在**,不是"还没实现",是 `Header.sender_device` 是一个常量占位符。
3. **无恢复机制**。密钥在 Android Keystore 里,设备丢失 = 身份永久丢失。没有社交恢复,没有阈值签名,没有"新设备接管"。

**为什么这是方向性问题**:Signal 花了五年才把"多设备 + 密钥轮换"做对(`sender_key` / `device_id` / linked devices),而 Syna 把 `device_id = 0` 写进了**签名覆盖的 header**里(`session.rs:220, 222`)。改成多设备意味着**所有 AAD 都要变**,所有已发出的密文的认证域都要变。

**判断**:如果 Syna 的目标是"两个人用"(服务端只允许一个 invite,实际上是 2 个身份),那这个模型够用。如果目标是任何更大的东西,**这是第一个必须重做的部分**,而且越晚越贵。

---

### 2.9 【P2】无密钥透明(Key Transparency),安全码是"事后诸葛亮"

`core/src/safety.rs` 实现了标准的 12 组 5 位数字安全码——和 Signal 的 safety number 同构,实现是对的(对称、域分隔、HKDF)。

但它解决的是"**如果你真的对比了**"的问题。现实中用户不对比。而 Syna 的威胁模型明确说"服务器不可信"——那服务器替换 `prekey_bundle` 里的签名公钥就是**零成本攻击**,安全码是唯一的防线,而它实际上是零使用率。

**前沿对照**:Signal 在 2026 年 8 月上线了 **Automatic Key Verification**——基于密钥透明日志(Cloudflare 提供基础设施,Trail of Bits 和另外两家做审计),客户端自动验证对端公钥是否在日志中一致,无需用户手动对比。这是"服务器不可信"从**声明**变成**可执行保证**的关键一步。

Syna 不需要自建 CT 式的日志,但至少应该提供一个**可选的** pinning / TOFU 机制:第一次见到某 ID 的公钥时记录指纹,之后变更必须显式确认。**这是几十行代码**,但它把"服务器可以静默替换密钥"变成"服务器替换密钥会被发现"。当前代码里**完全没有**这个机制——`refreshContact` 直接接受服务器返回的新 bundle。

---

## 3. 客户端架构

### 3.1 无发件箱(outbox)—— 2.1 的根因

代码里没有 outbox 这个概念。`retryMessage` 是**手动重试**:

```kotlin
// SynaRepository.kt:1345-1353
val failed = current.messages.firstOrNull { it.status == FAILED } ?: throw ...
current = current.copy(messages = current.messages.filterNot { it.id == messageId })
persistLocked()
```

它**删掉**失败的消息,然后重新走一遍完整的 `sendMessage`。对于 1:1 这碰巧安全(因为会话状态已持久化,重新加密会得到新 nonce),但**语义是错的**:用户看到的消息消失了又出现,`message_id` 变了,回执对不上,而且群组场景下会重复投递给已成功的成员。

**正确的形状**:消息一旦创建就应该有一个**稳定的 outbox 条目**,包含已加密的密文(或至少一个"已承诺的链序号"),重试时**重发同一份密文**。这既解决 2.1,也解决重复投递,也解决"发送中"UI 状态。

### 3.2 单一全局 Mutex 罩住网络 + 密码学 + 磁盘

```kotlin
// SynaRepository.kt:76
private val mutex = Mutex()
```

`sendMessage`、`sendGroupMessage`、`sendAttachment`、`pollOnce`、`syncGroups`、`downloadAttachment`、`updateAvatar`……**全部**在同一个 `mutex.withLock` 里。而锁内包含:

- 串行 HTTPS 请求(弱网下每次可达 30 秒超时);
- 全量状态 JSON 序列化 + AES-GCM + **fsync**(`SecureStateStore.kt:98`);
- 群组 N 次扇出。

后果:

- **发一条群消息期间,收消息、打字状态、回执、轮询全部阻塞**;
- `Dispatchers.Default`(`SynaRepository.kt:75`)是 CPU 密集池(核数上限,通常 4–8 线程),在上面做**同步 fsync** 会饿死整个调度器;
- 没有优先级:一个 200 MB 附件的下载会阻塞一条"好的"。

这是典型的"先保证正确性、后拆锁"的写法,本身可理解。但它的**方向性后果**是:**任何性能优化都会撞上这把锁**,而拆锁的前提是状态被分区——当前 `current: PersistedState` 是一个单体对象,拆不动。

### 3.3 全量状态 blob + fsync

每次 `persistLocked()` 都:

1. 把**整个** `PersistedState`(含所有消息、所有会话的 ratchet 状态、所有 prekey)序列化成 JSON;
2. AES-GCM 加密;
3. 写 tmp + `fd.sync()` + `ATOMIC_MOVE`。

写文件本身是**正确**的(原子、fsync 到位,`allowBackup="false"` 也挡住了备份回滚)。但:

- 状态随消息数线性增长,`MAX_MESSAGES = 5000`(`SynaRepository.kt:3419`)意味着每次保存都要序列化一个**可能几 MB** 的 JSON;
- 这个成本发生在**每一条消息、每一次状态变更**上;
- 没有"脏字段"概念,改一个 `read` 标志也要重写整个 blob。

**方向性**:应该拆成"小状态(会话/身份)"和"大状态(消息表)"两个存储,前者可以整体重写,后者应该用增量(SQLite / Room)。现在混在一起,未来无论加什么功能都会被这个 blob 拖住。

### 3.4 附件与本地数据

- **附件明文落盘**:`SynaRepository.kt:73` 的 `attachments` 目录直接用 `File(appContext.filesDir, "attachments")`,下载后解密结果直接写文件,**没有二次加密**。任何拿到 `filesDir` 的路径(root、调试版)都能直接读。
- **`usesCleartextTraffic="true"`**(`android/app/src/main/AndroidManifest.xml`):全局允许明文 HTTP。虽然实际连接走 TLS + 指纹 pinning,但这个开关意味着**任何一次配置失误**(指纹为空时 `allowUnknownCertificate = true`,见 `SynaRepository.kt:2579`)都会静默降级。
- **没有 `FLAG_SECURE`**:聊天界面可以被截屏 / 出现在最近任务缩略图里。
- **5000 条全局上限**(`MAX_MESSAGES`,`appendMessageLocked` 用 `takeLast`):这是**跨所有会话**的上限。两个活跃会话就会互相挤掉历史。对"阅后即焚"类应用这是设计选择,但代码里没有任何"已归档/已备份"的出口,等于**静默丢消息**。

---

## 4. 服务端

服务端代码质量不错(`#![forbid(unsafe_code)]`、类型清晰、有集成测试),但定位明确是"单用户自托管 relay"。方向性问题在于**它把单用户假设写进了不可扩展的地方**。

### 4.1 单 SQLite 连接 + 全局 Mutex

```rust
// server/src/api.rs:42
db: Mutex<Connection>,
```

所有请求串行化在一个 `rusqlite::Connection` 上。这对 2 个用户完全够用,但它意味着:

- 任何慢查询阻塞全部请求;
- 无法水平扩展(哪怕只是加一个读副本);
- 事务用 `connection.transaction()`(`store.rs:259, 571, ...`)——rusqlite 默认是 `DEFERRED`,意味着"读后写"的事务会经历**升级锁**,在高并发下产生 `SQLITE_BUSY`。目前因为全局 Mutex 不存在并发,所以这个隐患被掩盖了——**一旦拆锁就会暴露**。

### 4.2 无 TTL、无配额、无速率限制

- **信封无 TTL**:`store.rs` 里 blob 有 `expires_at`(`store.rs:656-676`),但**信封(envelope)没有**。一个不轮询的客户端,其收件箱会**无限增长**。这是最容易被滥用的地方:任何持有 token 的人可以无限 POST 信封,把服务器磁盘写满。
- **无速率限制**:`api.rs` 里没有任何 per-token / per-IP 的限流。`MAX_PENDING_NONCES = 128`(`api.rs:1329`)限制的只是**待签名的 nonce 池**,不是请求速率;且池满时会**驱逐最旧的**(`api.rs:271-272`)——这意味着攻击者可以用大量并发 auth 请求把合法用户的 nonce 挤掉,制造**认证失败 DoS**。
- **无每用户配额**:附件上传无大小上限检查,`grantBlob` 的 recipients 无上限。

### 4.3 明文 bearer token + 明文数据库

- Token 在 `Authorization: Bearer <token>` 里明文传输(TLS 保护传输,但**服务器日志**会记录 header)。`api.rs:1209-1216` 只做 `strip_prefix("Bearer ")`。
- Token 在 SQLite 里**明文存储**(`lookup_token` 直接比较)。数据库文件本身也**不加密**(`SYNA_DB` 默认 `syna.db`,`PRAGMA` 只有 WAL / foreign_keys / busy_timeout)。
- `setup_code` / `invite_code` 在**启动时打印到 stdout**(`main.rs:81, 85`),进入 systemd journal 或 docker logs。

对一个"自托管、你自己是运维"的模型,这些可以接受。但 `protocol.md` 自称的威胁模型里服务器是 honest-but-curious——**明文 token 让"服务器被短暂攻破"升级为"所有会话被长期劫持"**。

### 4.4 无 ALPN / HTTP/2、无优雅关闭、无后台 GC

```rust
// server/src/main.rs:103-109
let config = axum_server::tls_rustls::RustlsConfig::from_config(Arc::new(
    tls::server_config(&material)?,
));
axum_server::bind_rustls(address, config)
    .serve(app(state).into_make_service())
    .await?;
```

- `server/src/tls.rs` 里**没有任何 ALPN 配置**(全文件 `alpn` 零命中)。`RustlsConfig::from_config` 不会自动加 `h2`。结果是**只能 HTTP/1.1**,每个请求一次 TLS 往返,对移动端轮询是显著开销。
- **无 graceful shutdown**(没有 `with_graceful_shutdown`):SIGTERM 时正在处理的事务被硬切,WAL 回滚,客户端看到连接重置。
- **无后台 GC**:blob 的 `expires_at` 有,但**没有定时任务去删**。`store.rs:656` 附近有删除过期 blob 的函数,但 `main.rs` 没有 spawn 任何清理任务。结果是过期 blob **永久留在磁盘上**,与"消息过期即删除"的承诺矛盾。

### 4.5 邀请/设置码的安全细节

`mark_invite_used` 是一个"检查后写"(`store.rs:364-380` 分成 `invite_used` + `mark_invite_used` 两个函数),不是原子操作。两个并发请求可以都通过检查。对"只允许 2 个用户的服务器"这不算事,但它是**模式问题**:`check-then-act` 在别处(比如 `has_member`)复用时会变成真实漏洞。

---

## 5. 与前沿实现的对照

| 能力 | Syna 现状 | Signal(2025–2026) | MLS / IETF |
|---|---|---|---|
| 1:1 棘轮 | Double Ratchet(X25519) | Double Ratchet + **PQXDH** 初始握手 + **SPQR/Triple Ratchet** 长期 PQ | — |
| 群组 | pairwise 扇出,无 FS/PCS | Sender Keys(组内 FS,弱 PCS)→ 正在向 PQ 迁移 | **RFC 9420 TreeKEM**:O(log n) 更新、群组 FS + PCS、移除即重密钥 |
| PQ 迁移 | 无,无抽象预留 | 已上线(PQXDH 2023,SPQR 2025) | `draft-ietf-mls-pq-ciphersuites`(ML-KEM 混合),2026-11 进 IESG last call |
| 密钥验证 | 手动安全码 | **Automatic Key Verification**(2026-08,密钥透明日志 + 3 家审计) | — |
| 多设备 | 无(`device_id = 0`) | 完整 linked devices + sender key 分发 | MLS 天然支持(每个设备一个 leaf) |
| 元数据保护 | 无填充 | 密封发送者(Sealed Sender) | — |

**关键判断**:Syna 的 1:1 协议**在 2023 年的标准下是正确的**。它的问题不是"没跟上 2026",而是**它没有为"跟上"预留任何接缝**——套件字段是死的(`SUITE_CLASSIC` 硬编码在 `encrypt_with_group` 里,`session.rs:218`),KDF 吃定长 DH 输出,header 里 `device_id` 是常量。这三处加起来,意味着**每一次前沿迁移都是协议重写**。

---

## 6. 优先级路线图

### P0 —— 在有任何真实用户之前必须修

| # | 问题 | 位置 | 修法 |
|---|---|---|---|
| 1 | **nonce 复用**(加密→发送→落盘非原子) | `SynaRepository.kt:1797-1819`, `1290-1337` | 引入 outbox:`prepare → persist → send → 失败重发同一密文`。核心库提供 `PendingCiphertext` 形状强制这个顺序。 |
| 2 | **认证前变更会话状态** | `core/src/session.rs:268-316` | `decrypt` 在副本上演算,`open()` 成功后提交;或改成纯函数返回 `(pt, new_state)`。 |
| 3 | 群消息不校验发送者成员身份 | `SynaRepository.kt:3121-3131` | 解密前校验 `senderIdHex ∈ group.members` 且 `epoch == group.epoch`。 |

### P1 —— M2 之前

| # | 问题 | 修法 |
|---|---|---|
| 4 | 填充未实现 | 按 §6 实现桶填充。**越晚越贵**(破坏性变更)。 |
| 5 | 跨 ratchet 乱序丢失 | 实现 `pn` 跳过密钥 + `used_ratchet_pubs`。 |
| 6 | CBOR 解码非 canonical | `decode` 拒绝非 deterministic 编码、重复键。 |
| 7 | 无 outbox → 无可靠投递 | 与 #1 一起做。 |
| 8 | 服务端无信封 TTL / 无限流 | 加 `expires_at` + 后台 GC + per-token 速率限制。 |
| 9 | 全局 Mutex 罩住 fsync | 拆"小状态/大状态",大状态用 Room/SQLite;网络移出锁。 |
| 10 | 附件明文落盘 | 附件用 Keystore 派生的密钥做二次加密。 |

### P2 —— 架构性,需要单独设计

| # | 问题 | 说明 |
|---|---|---|
| 11 | 身份模型无法演进 | `SynaId = H(pk)[0..16]` 锁死换钥;`device_id` 常量锁死多设备。需要"身份 = 一组可轮换的密钥 + 签名链"模型。这一项如果要做,**建议在 P0/P1 之后再评估**,因为它是唯一会推翻全部现有密文的改动。 |
| 12 | 群组无 FS/PCS | 抽象出 `GroupCipher` 接口,为 MLS 留位;短期内至少实现"成员变更即重密钥"。 |
| 13 | 无 PQ 抽象 | 把 `kdf_root` 输入从定长改字节串,让 `SUITE_*` 真正生效。几行代码,决定未来。 |
| 14 | 无密钥透明 / pinning | 至少做 TOFU pinning:首次见到的 `(id, pk)` 记录指纹,变更需显式确认。 |
| 15 | 服务端单连接 | 连接池 + 显式 `BEGIN IMMEDIATE`(避免 DEFERRED 升级锁)。 |

---

## 7. 与既有审计的关系

`docs/reviews/2026-11-30-audit/consolidated.md` 已经覆盖了:ratchet-before-auth(S1)、若干输入校验(S2–S12)。本报告的 2.2 与之**同源**,但从"单包 DoS + 状态被持久化污染"的角度重新定性,并指出客户端 `sessions` map 持有可变引用的放大效应。

**本报告新增的、不在既有审计里的**:

- **2.1 nonce 复用**(发送管道非原子)—— 这是最严重的一条,既有审计里没有。
- **2.3 跨 ratchet 乱序 / `used_ratchet_pubs` 缺失** —— 规范-实现缺口。
- **2.5 CBOR decode 宽松 vs. transcript 用原始字节** —— 签名歧义。
- **2.6 群组不校验发送者成员身份** + `MAX_GROUP_MEMBERS` 与规范不一致(256 vs 100)。
- **2.9 无 key transparency / 无 pinning**。
- **3.1–3.3 客户端无 outbox / 单锁 / 全量 blob** 的系统性分析。
- **4.2–4.4 服务端无信封 TTL、无限流、无 ALPN/HTTP2、无 graceful shutdown、无 GC**。
- **第 5 节**与 Signal / MLS 的前沿对照,以及"没有预留接缝"这一结构性判断。

---

## 8. 最后一句

这个项目最值得肯定的地方,是 `docs/protocol.md` —— 它诚实地写了"我们防什么、不防什么",甚至专门有一节讲**填充只能隐藏桶内长度、不能隐藏时序**。这种诚实是稀缺的。

而它最大的风险恰恰来自这份诚实:**规范把约束写清楚了,但实现层没有机制去强制这些约束**。nonce 复用、认证前变更状态、群发送者不校验——这三条都不是"写错了",而是"协议假设了一个调用方会遵守的契约,而调用方没有"。

**把契约变成类型系统的一部分**(`PendingCiphertext`、`&self` 的 decrypt、`GroupCipher` trait),比修任何单个 bug 都更有价值。

---

*本报告为只读评审的产出。所有引用均可在对应 `file:line` 处复核。*
