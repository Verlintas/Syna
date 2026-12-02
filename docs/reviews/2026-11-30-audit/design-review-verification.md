# 外部设计评审复核记录

> 复核对象：[../2026-11-30-design-review.md](../2026-11-30-design-review.md)
> 来源说明：该文件由用户提供并放入仓库，用户注明由 Anthropic Claude Opus 5.5 研究和编写。
> 本文件只记录主代理的独立复核，不修改原报告。
> 复核方式：只读代码 + 文档；行号基于 2026-11-30 工作树。

## 0. 总体评价

这份设计评审的质量明显高于常规"架构建议"：它抓住了一个既有审计遗漏的**灾难性缺陷（发送管道非原子导致的 AES-GCM nonce 复用）**，并把若干规范-实现缺口串成了同一条结构性主线——**协议写明了约束，但核心库没有用 API 形状强制调用方遵守**。这个判断是正确的。

同时，报告有 5 处事实性错误或过度表述，主要集中在服务端已有上限、日志、联系人密钥变更和"任何 persist 都会写污染状态"。下面逐条给出复核结论。

**复核结果：新增 1 个 P0、4 个 P1、3 个 P2；修正 5 处事实错误。**

---

## 1. 新增且确认的关键问题

### 1.1 【P0，确认】发送管道非原子导致 nonce 复用

**原报告结论**：`encrypt → send → persist` 的顺序下，进程在 send 后、persist 前死亡，重启后从旧状态重新加密，会复用同一 `(message_key, nonce)`。

**复核：成立，而且群组路径比报告描述得更严重。**

证据链：

1. nonce 完全由链密钥决定：`core/src/session.rs:704-710`，`nonce = HMAC-SHA256(CK, 0x03)[0..12]`，`send_n`/`message_number` 不参与派生。同一链步必然得到同一 nonce。
2. `Session::encrypt_with_group` 先推进 `send_chain`，再构造 header（`session.rs:190-235`）；header 含随机 `message_id` 和新 `timestamp`，因此第二次加密即使明文相同，AAD 也不同。
3. 1:1 发送顺序：`session.encrypt` → `client.sendEnvelope` → `upsertSessionLocked` → `persistLocked`（`SynaRepository.kt:1797-1819`）。persist 之前进程死亡，磁盘仍是发送前的链状态。
4. 群组发送顺序：循环内对每个成员 `encryptGroup` + `sendEnvelope`，但只在**整个循环结束后** `persistLocked`（`SynaRepository.kt:1290-1337`）。更严重的是：某个成员发送抛异常时，该成员的会话已在内存中推进，却**没有** `upsertSessionLocked`；`current.sessions` 仍是旧状态。之后只要发生服务器切换（`switchServer` 会 `sessions.clear()` + `restoreSessionsLocked()`，`SynaRepository.kt:660-684`）或进程重启，该成员的链状态就会回滚。
5. `restoreSessionsLocked()` 从持久化的 `SessionRecord.state` 重建会话（`SynaRepository.kt:1747-1763`），确认回滚路径。
6. `retryMessage` 删除旧消息后重新走完整发送（`SynaRepository.kt:1345-1404`），不会重发同一份密文。

**最现实的触发序列**（不需要极端条件）：

- 群发消息给 A、B；A 成功，B 的 HTTP 响应丢失（服务器实际已收）；
- B 的会话链状态未持久化；
- 用户切换服务器或重启 App；
- 用户重试该群消息；
- B 的会话从旧链状态重建，重新加密 → 同一 key/nonce，但 header/AAD 不同，且 B 已持有上一份密文。

1:1 的窗口较窄（send 与 persist 之间进程死亡），但群组部分失败 + 切换服务器/重启的窗口是常态。

**影响**：AES-GCM 同 key/nonce 下两条不同密文 → 可恢复明文 XOR；GCM 认证密钥 H 可被恢复，可对**该消息密钥**伪造密文。不是整个会话立即崩溃，但击穿了该消息的机密性与完整性，属于密码学级失效。

**修复**：报告提出的 `prepare → persist → send → 失败重发同一密文` 是正确的。建议：

- 核心库新增 `PendingCiphertext`（或 `prepare_*` + `commit`/`abort`），`encrypt` 不再直接可变提交；
- Android 增加持久化 outbox：消息先落盘（含已加密密文、稳定 message ID、目标会话/成员列表），再发送；重试只重发原密文；
- 群发按成员记录 outbox 状态，已成功成员不重发；
- 回归测试模拟"send 成功后 persist 失败/进程重启"，断言不会出现相同 nonce 的第二条密文。

### 1.2 【P1，确认】跨 ratchet 乱序未实现

`previous_chain_length` 只在 `session.rs:233` 写入 header，全文件没有读取；`decrypt` 只处理同一链内的 `message_number < recv_n`（`session.rs:282-285`），没有把旧发送链的跳过密钥保留到 `pn`。也没有 `used_ratchet_pubs` 集合，重复的旧 `dh_public` 会再次触发 DH 步进。与 `docs/protocol.md` §5 的 MUST 不符。

### 1.3 【P1，确认】填充完全未实现

`grep -rn 'pad_len|bucket|unpad' core/src android/app/src/main/java` 零命中；`docs/m1-status.md:145` 已把它列为已知缺口。方向性判断正确：密文长度等于明文长度，且上线后再加填充是破坏性变更。应作为 v1 发布前的协议决策，而不是普通待办。

### 1.4 【P1，确认】群组抽象与成员校验

- `MAX_GROUP_MEMBERS = 256`（`core/src/group.rs:30`），`docs/protocol.md:546,935` 写的是 100。代码与规范不一致。
- 群消息只校验 `membership_hash`，不校验 `info.senderIdHex ∈ group.members`（`SynaRepository.kt:3121-3129`）；服务端 `send_envelope` 也不校验 group_id 成员关系（`server/src/api.rs:798-807`）。此条与既有审计 S6 重复，不是新发现。
- `encryptGroup` 把 group_id/epoch/membership_hash 直接塞进 pairwise header（`session.rs:225-227`），没有 `GroupCipher` 抽象；未来换 MLS 需要重写 envelope 层。判断成立。
- 无群组 FS/PCS、成员移除不重密钥、O(n) 串行扇出：均属实，但属于 v1 已知取舍（`docs/m1-status.md`、`docs/00-decisions.md`），不是实现缺陷。

### 1.5 【P1，确认】CBOR 解码不校验 canonical 性

`core/src/cbor.rs:41-48` 的 `decode` 只拒绝尾随字节；`get()` 取第一个匹配键（`cbor.rs:126-137`），不拒绝重复键、非最短整数编码。签名验证对**重新编码**后的 canonical 字节进行（`identity.rs:284-292`），而握手 transcript 对**收到的原始字节**做哈希（`session.rs:729-744` 一带）。两套字节观确实并存。

**修正原报告的定性**：这构成"同一身份文档的多种原始编码可通过同一签名验证"的不变量缺口，但未找到可直接冒充他人或降级会话的攻击路径。定为 **Medium**，不是 P1 安全漏洞；修法是让 `decode` 拒绝非 deterministic 编码和重复键，使"原始字节 == canonical 字节"成为可依赖不变量。

### 1.6 【P2，确认】身份模型无法演进

`SynaId = SHA-256(Ed25519 pub)[0..16]`（`core/src/encoding.rs:47-51`）；`device_id` 在签名 header 中固定为 0（`session.rs:220-222`）。这与 v1 明确的"无恢复、无多设备"决策一致（`docs/00-decisions.md`、ADR-0003），不是缺陷；但报告关于"换钥=换 ID，所有 AAD 需变"的结构性判断成立，应作为未来协议演进的 P2 设计项，而不是 v1 修复项。

### 1.7 【P2，确认】联系人密钥无 pinning

`refreshContact` 拉取新 bundle 后直接 `upsertContactLocked`；`upsertContactLocked` 在签名公钥变化时把 `verified` 置 false（`SynaRepository.kt:3269-3290`），但 `refreshContact` 仍提示 "Profile refreshed."，没有阻断或显式警告。手动安全码验证存在（`setContactVerified`），所以原报告"完全没有机制"**过度**；准确说法是"没有 TOFU pinning / 密钥变更阻断"。

### 1.8 【P1，确认】附件明文落盘

下载后 `decryptBlob` 的结果直接 `file.writeBytes(plaintext)` 到 `filesDir/attachments/<blobId>`（`SynaRepository.kt:887-895`），上传时也把明文写本地（`:1205`）。没有二次加密。属实，属于 M3 "Keystore/at-rest encryption" 范围。

---

## 2. 需要修正的事实错误

| 原报告说法 | 复核结果 | 证据 |
|---|---|---|
| "附件上传无大小上限检查" | **错误**。单 blob 100 MiB，按 owner 1 GiB 配额，grant 最多 256 人 | `server/src/api/blobs.rs:23,58-62,182`；`store.rs:15,696` |
| "grantBlob 的 recipients 无上限" | **错误**。最多 256，且拒绝重复 | `server/src/api/blobs.rs:25,182-195` |
| "过期 blob 永久留在磁盘上" | **过度**。没有后台定时任务，但每次 reserve/download 都会 `sweep_expired` 并删除文件；只有长期无 blob 操作时才会滞留 | `server/src/api/blobs.rs:67,227,268-279` |
| "服务器日志会记录 Authorization header" | **无证据**。代码只把 HeaderMap 传给 `authenticate_bearer`，没有日志输出；`main.rs` 确实把 setup/invite code 打印到 stdout | `api.rs:729-970,1205`；`main.rs:80-96` |
| "任何后续 persistLocked 都会把污染的会话写盘" | **不准确**。`persistLocked` 序列化的是 `current.sessions`（已序列化快照），不是 `sessions` 里的活对象；污染状态只会在之后对**同一 peer** 调用 `upsertSessionLocked` 时写入 | `SynaRepository.kt:3227-3243,3345-3355` |
| "已退群成员仍可对群成员发消息" | **场景不准确**。membership_hash 变化会拒绝旧状态消息；真实缺口是"当前 hash + 非成员 sender"（恶意服务器/当前成员可构造） | `SynaRepository.kt:3121-3129` |
| "blocked 用户能绕过群聊 block" | **不是缺陷**。`docs/00-decisions.md:100`、`docs/m1-status.md:97-99` 明确 block 只作用于 1:1，群消息和群成员关系不受影响 | `docs/00-decisions.md:99-100`；`docs/m1-status.md:97-99` |

另外两处需要保留意见：

- **外部资料**：RFC 9750、arXiv 2502.18303、Signal Automatic Key Verification（2026-08）、MLS PQ ciphersuite 的 IESG 时间线，本复核未独立核验。它们不影响代码层结论，但引用前应另行确认。
- **"nonce 复用很常见"**：1:1 路径需要"send 后、persist 前进程死亡"这一较窄窗口；群组部分失败 + 切换服务器/重启才是高频路径。结论仍为 P0，但触发条件应写清楚，避免被误解为"每次发送都复用"。

---

## 3. 对既有审计的增量

原报告声称"新增、既有审计没有"的条目，逐条对照：

| 原报告条目 | 是否新增 | 说明 |
|---|---|---|
| 2.1 nonce 复用 | **是** | 既有审计未覆盖，确认为新的 P0 |
| 2.3 跨 ratchet 乱序 / used_ratchet_pubs | **是** | 既有审计只提到 `previous_chain_length` 未用于旧链，未单列 |
| 2.5 CBOR decode 宽松 | **是** | 新发现，但严重度下调为 Medium |
| 2.6 群发送者成员校验 | **否** | 既有审计 S6 已覆盖 |
| 2.6 256 vs 100 | **是** | 新的规范不一致 |
| 2.9 无 key transparency / pinning | **部分新增** | 既有审计未覆盖联系人密钥变更；但手动验证存在 |
| 3.1–3.3 无 outbox / 单锁 / 全量 blob | **部分新增** | 既有审计 R2/R3/R4 已覆盖单锁、blob、重试；"无 outbox"是更准确的根因表述 |
| 4.2–4.4 无信封 TTL、无限流、无 ALPN/HTTP2、无 graceful shutdown、无 GC | **部分新增** | TTL/限流/优雅关闭已覆盖；ALPN 是新发现；"无 GC"需修正为"无定时 GC" |
| 第 5 节前沿对照 | **是** | 外部资料，未核验 |

---

## 4. 修订后的 P0（在既有审计基础上）

按"真实用户前必须修"排序：

1. **发送管道原子化 + outbox**（本报告 2.1 / 既有 R4）：禁止 `encrypt → send → persist`；重试重发同一密文；群发按成员记录状态。
2. **Ratchet 事务化**（既有 S1 / 本报告 2.2）：认证成功后才提交状态。
3. **群发送者成员校验**（既有 S6）：解密/展示前校验 `senderId ∈ group.members`，并校验 `epoch == group.epoch`；服务端镜像校验。`blocked` 在 group 分支之后是文档化行为（block 仅作用于 1:1），不要改动。
4. **多邀请/成员模型**（既有功能 #1）。
5. **`DELETE /v1/identity` + Reset 流程**（既有功能 #2）。
6. **Token 哈希化 + 吊销 + DB 权限**（既有 S4）。
7. **认证 nonce 池 + 限流**（既有 S2）。
8. **信封配额/TTL/大小上限**（既有 S3）。
9. **Android release 禁明文**（既有 S5）。

## 5. 修订后的 P1（新增项加粗）

10. **填充（发布前决策）**
11. **跨 ratchet 乱序 + used_ratchet_pubs**
12. **CBOR 严格 canonical 解码**
13. **附件本地二次加密**
14. **联系人密钥 TOFU pinning / 变更警告**（可从 P2 提前）
15. Burn-after-reading
16. 回执/输入状态默认关闭
17. 成员退群
18. OPK 只在变化时重置
19. 通知路由去重
20. 持久化迁移 + last-good
21. 媒体索引 + 搜索锚点

## 6. P2（方向性，单独立项）

22. 身份模型演进（可轮换密钥 + 签名链）
23. `GroupCipher` 抽象 / MLS 评估
24. PQ 抽象（`kdf_root` 输入改字节串、SUITE 真正参与派生）
25. 服务端连接池 + `BEGIN IMMEDIATE` + ALPN/HTTP2 + 优雅关闭 + 定时 GC
26. 全局 5000 条消息上限的归档/导出策略

---

## 7. 结论

原报告最有价值的不是"又列了一堆问题"，而是指出**协议约束没有在核心库 API 上被强制**。nonce 复用是这条主线最严重的后果，且修复它会顺带解决重试重复、发送状态、群发部分失败三个既有问题。因此建议把"outbox + `PendingCiphertext`"作为下一阶段的第一项工作，而不是先修单个 bug。

原报告中关于服务端上限、日志和密钥变更机制的错误，不影响主线判断，但不应原样进入实施清单。
